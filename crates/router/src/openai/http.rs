//! One HTTP exchange with an agent API, its answer read as it arrives: `http://` over
//! `TcpStream` here, `https://` through the host's client ([`crate::env::HttpsOpen`]) on a
//! helper thread. Every wait observes the caller's [`Patience`], an answer is bounded to
//! [`RESPONSE_LIMIT`], and no error names a path or the key.

use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, sync_channel};
use std::time::{Duration, Instant};

use anyhow::{Context, Result, anyhow, bail, ensure};

use super::Endpoint;
use crate::env::HttpsCall;
use crate::routing::WebUrl;

/// The most bytes one answer may take, headers and framing included, as for OpenCode.
pub(super) const RESPONSE_LIMIT: usize = 16 * 1024 * 1024;
const HEAD_LIMIT: usize = 64 * 1024;
/// How long one address may take to connect; a name with several tries each.
const CONNECT: Duration = Duration::from_secs(5);
/// How often a wait looks at the cancel flag, and at a socket with nothing to read.
const WAIT_SLICE: Duration = Duration::from_millis(50);
const SOCKET_PAUSE: Duration = Duration::from_millis(5);
const USER_AGENT: &str = "hex";

/// How long a caller waits, and the flag that ends the wait early.
#[derive(Clone, Copy)]
pub struct Patience<'a> {
    until: Instant,
    cancelled: &'a AtomicBool,
}

/// The caller's flag ended a request.
#[derive(Debug)]
pub struct Cancelled;

impl std::fmt::Display for Cancelled {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("the request was cancelled")
    }
}

impl std::error::Error for Cancelled {}

impl<'a> Patience<'a> {
    pub fn new(timeout: Duration, cancelled: &'a AtomicBool) -> Self {
        Self {
            until: Instant::now() + timeout,
            cancelled,
        }
    }

    pub(super) fn left(&self) -> Duration {
        self.until.saturating_duration_since(Instant::now())
    }

    fn check(&self, server: &str) -> Result<()> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err(Cancelled.into());
        }
        ensure!(!self.left().is_zero(), "{server} took too long to answer");
        Ok(())
    }

    /// The next thing a helper thread sends, or `None` once it is done.
    fn receive<T>(&self, from: &Receiver<T>, server: &str) -> Result<Option<T>> {
        loop {
            self.check(server)?;
            match from.recv_timeout(self.left().min(WAIT_SLICE)) {
                Ok(item) => return Ok(Some(item)),
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => return Ok(None),
            }
        }
    }

    /// Runs `step` on a non-blocking socket until it does something. `gave_up` is asked while
    /// it can't, and ends the wait as a broken pipe.
    fn step(
        &self,
        server: &str,
        mut step: impl FnMut() -> io::Result<usize>,
        gave_up: impl Fn() -> bool,
    ) -> Result<io::Result<usize>> {
        loop {
            self.check(server)?;
            match step() {
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                    if gave_up() {
                        return Ok(Err(io::ErrorKind::BrokenPipe.into()));
                    }
                    std::thread::sleep(self.left().min(SOCKET_PAUSE));
                }
                Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
                done => return Ok(done),
            }
        }
    }
}

/// An answer: its status, and a body still arriving.
pub(super) struct Response {
    pub(super) status: u16,
    server: String,
    source: Source,
    /// Bytes read so far.
    read: usize,
}

enum Source {
    Socket {
        stream: TcpStream,
        /// Read with the head, not yet decoded.
        early: Vec<u8>,
        framing: Framing,
    },
    Host(Receiver<io::Result<Vec<u8>>>),
}

enum Framing {
    Length(usize),
    Chunked(Chunks),
    /// No length given: the body ends when the server closes.
    Close,
}

/// One request to `path` under the endpoint's base URL. Returns once the answer's head is in,
/// whatever its status.
pub(super) fn open(
    endpoint: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&[u8]>,
    patience: Patience<'_>,
) -> Result<Response> {
    patience.check(endpoint.server())?;
    if endpoint.address.scheme == "https" {
        open_https(endpoint, method, path, body, patience)
    } else {
        open_http(endpoint, method, path, body, patience)
    }
}

fn open_https(
    endpoint: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&[u8]>,
    patience: Patience<'_>,
) -> Result<Response> {
    let open = endpoint
        .https
        .context("no HTTPS client configured on Router")?;
    let url = format!("{}{path}", endpoint.base);
    let (method, key, body) = (
        method.to_owned(),
        endpoint.key.clone(),
        body.map(<[u8]>::to_vec),
    );
    let timeout = patience.left();
    let (head_tx, head_rx) = sync_channel(1);
    let (body_tx, body_rx) = sync_channel(8);
    // The host's client blocks, so it runs beside the wait. A caller that stops waiting drops
    // the channels, which ends this thread at its next read; `timeout` bounds that read.
    std::thread::Builder::new()
        .name("agent-api".into())
        .spawn(move || {
            let answer = open(&HttpsCall {
                method: &method,
                url: &url,
                bearer_key: key.as_ref().map(|key| key.expose()),
                user_agent: USER_AGENT,
                body: body.as_deref(),
                timeout,
            });
            let mut answer = match answer {
                Ok(answer) => answer,
                Err(error) => {
                    let _ = head_tx.send(Err(error));
                    return;
                }
            };
            if head_tx.send(Ok(answer.status)).is_err() {
                return;
            }
            let mut buffer = vec![0; 16 * 1024];
            loop {
                let read = match answer.body.read(&mut buffer) {
                    Ok(0) => return,
                    Ok(read) => Ok(buffer[..read].to_vec()),
                    Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
                    Err(error) => Err(error),
                };
                let failed = read.is_err();
                if body_tx.send(read).is_err() || failed {
                    return;
                }
            }
        })
        .context("Could not start a request")?;
    let status = patience
        .receive(&head_rx, endpoint.server())?
        .context("the request stopped")??;
    Ok(Response {
        status,
        server: endpoint.server().to_owned(),
        source: Source::Host(body_rx),
        read: 0,
    })
}

fn open_http(
    endpoint: &Endpoint,
    method: &str,
    path: &str,
    body: Option<&[u8]>,
    patience: Patience<'_>,
) -> Result<Response> {
    let server = endpoint.server();
    let stream = connect(endpoint, patience)?;
    stream.set_nonblocking(true)?;
    let mut head = format!(
        "{method} {}{path} HTTP/1.1\r\nHost: {server}\r\nUser-Agent: {USER_AGENT}\r\n\
         Accept: application/json, text/event-stream\r\nConnection: close\r\n",
        endpoint.base_path(),
    );
    if let Some(key) = &endpoint.key {
        head.push_str("Authorization: Bearer ");
        head.push_str(key.expose());
        head.push_str("\r\n");
    }
    if let Some(body) = body {
        head.push_str(&format!(
            "Content-Type: application/json\r\nContent-Length: {}\r\n",
            body.len()
        ));
    }
    head.push_str("\r\n");
    // A server may answer (a 401, a 413) and stop reading before the whole request is sent, so
    // a send that stalls or fails still looks for the answer.
    let mut unsent = false;
    'send: for mut pending in [head.as_bytes(), body.unwrap_or_default()] {
        while !pending.is_empty() {
            let sent = patience.step(
                server,
                || (&stream).write(pending),
                || stream.peek(&mut [0]).is_ok(),
            )?;
            match sent {
                Ok(written) if written > 0 => pending = &pending[written..],
                _ => {
                    unsent = true;
                    break 'send;
                }
            }
        }
    }
    let mut bytes = Vec::new();
    let (status, framing) = loop {
        if let Some(end) = bytes.windows(4).position(|w| w == b"\r\n\r\n") {
            let (status, framing) = parse_head(&bytes[..end])
                .with_context(|| format!("{server} didn't answer with HTTP"))?;
            bytes.drain(..end + 4);
            // `100 Continue` and its like come before the answer.
            if (100..200).contains(&status) {
                continue;
            }
            break (status, framing);
        }
        ensure!(
            bytes.len() <= HEAD_LIMIT,
            "{server} didn't answer with HTTP"
        );
        let mut buffer = [0; 16 * 1024];
        match patience.step(server, || (&stream).read(&mut buffer), || false)? {
            Ok(read) if read > 0 => bytes.extend_from_slice(&buffer[..read]),
            _ if unsent => bail!("{server} stopped reading the request"),
            _ => bail!("{server} hung up without answering"),
        }
    };
    Ok(Response {
        status,
        server: server.to_owned(),
        read: bytes.len(),
        source: Source::Socket {
            stream,
            early: bytes,
            framing,
        },
    })
}

fn parse_head(head: &[u8]) -> Result<(u16, Framing)> {
    let head = std::str::from_utf8(head)?;
    let mut lines = head.split("\r\n");
    let first = lines.next().unwrap_or_default();
    ensure!(first.starts_with("HTTP/1."), "not HTTP/1");
    let status = first
        .split_whitespace()
        .nth(1)
        .context("no status")?
        .parse()?;
    let mut framing = Framing::Close;
    for (name, value) in lines.filter_map(|line| line.split_once(':')) {
        let value = value.trim();
        if name.eq_ignore_ascii_case("transfer-encoding") {
            ensure!(value.eq_ignore_ascii_case("chunked"), "unknown framing");
            framing = Framing::Chunked(Chunks::default());
        } else if name.eq_ignore_ascii_case("content-length")
            && !matches!(framing, Framing::Chunked(_))
        {
            framing = Framing::Length(value.parse()?);
        }
    }
    Ok((status, framing))
}

impl Response {
    /// The body's next bytes, or `None` at its end. A body cut short is an error.
    pub(super) fn next(&mut self, patience: Patience<'_>) -> Result<Option<Vec<u8>>> {
        let server = &self.server;
        let cut = || anyhow!("{server} stopped partway through its answer");
        match &mut self.source {
            Source::Host(chunks) => {
                let Some(chunk) = patience.receive(chunks, server)? else {
                    return Ok(None);
                };
                let chunk = chunk.map_err(|_| cut())?;
                self.read += chunk.len();
                ensure!(
                    self.read <= RESPONSE_LIMIT,
                    "{server} answered more than 16 MiB"
                );
                Ok(Some(chunk))
            }
            Source::Socket {
                stream,
                early,
                framing,
            } => loop {
                match framing {
                    Framing::Length(0) => return Ok(None),
                    Framing::Chunked(chunks) if chunks.done() => return Ok(None),
                    _ => {}
                }
                let mut raw = std::mem::take(early);
                if raw.is_empty() {
                    let mut buffer = [0; 16 * 1024];
                    let read = patience
                        .step(server, || stream.read(&mut buffer), || false)?
                        .map_err(|_| cut())?;
                    if read == 0 {
                        return match framing {
                            Framing::Close => Ok(None),
                            _ => Err(cut()),
                        };
                    }
                    self.read += read;
                    ensure!(
                        self.read <= RESPONSE_LIMIT,
                        "{server} answered more than 16 MiB"
                    );
                    raw.extend_from_slice(&buffer[..read]);
                }
                let body = match framing {
                    Framing::Close => raw,
                    Framing::Length(left) => {
                        raw.truncate(*left);
                        *left -= raw.len();
                        raw
                    }
                    Framing::Chunked(chunks) => chunks
                        .decode(&raw)
                        .with_context(|| format!("{server} didn't answer with HTTP"))?,
                };
                // A read may hold only framing.
                if !body.is_empty() {
                    return Ok(Some(body));
                }
            },
        }
    }

    /// The rest of the body, as far as `most` bytes.
    pub(super) fn rest(&mut self, most: usize, patience: Patience<'_>) -> Result<Vec<u8>> {
        let mut body = Vec::new();
        while body.len() < most
            && let Some(more) = self.next(patience)?
        {
            body.extend_from_slice(&more);
        }
        body.truncate(most);
        Ok(body)
    }
}

/// `Transfer-Encoding: chunked`, decoded however the reads split it.
#[derive(Default)]
struct Chunks {
    state: Chunk,
    line: Vec<u8>,
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
enum Chunk {
    #[default]
    Size,
    Data(usize),
    /// The line end after a chunk's data.
    DataEnd,
    /// Header lines after the last chunk, to an empty one.
    Trailer,
    Done,
}

impl Chunks {
    fn done(&self) -> bool {
        self.state == Chunk::Done
    }

    fn decode(&mut self, mut raw: &[u8]) -> Result<Vec<u8>> {
        let mut out = Vec::with_capacity(raw.len());
        while !raw.is_empty() && !self.done() {
            if let Chunk::Data(left) = self.state {
                let taken = left.min(raw.len());
                out.extend_from_slice(&raw[..taken]);
                raw = &raw[taken..];
                self.state = match left - taken {
                    0 => Chunk::DataEnd,
                    left => Chunk::Data(left),
                };
                continue;
            }
            let end = raw.iter().position(|&byte| byte == b'\n');
            self.line
                .extend_from_slice(&raw[..end.unwrap_or(raw.len())]);
            ensure!(self.line.len() <= HEAD_LIMIT, "a chunk line is too long");
            let Some(end) = end else { break };
            raw = &raw[end + 1..];
            let line = std::mem::take(&mut self.line);
            let line = std::str::from_utf8(&line)?.trim();
            self.state = match self.state {
                Chunk::Size => {
                    let size = line.split(';').next().unwrap_or_default().trim();
                    match usize::from_str_radix(size, 16)? {
                        0 => Chunk::Trailer,
                        size => Chunk::Data(size),
                    }
                }
                Chunk::DataEnd => {
                    ensure!(line.is_empty(), "a chunk is longer than its size");
                    Chunk::Size
                }
                Chunk::Trailer if line.is_empty() => Chunk::Done,
                state => state,
            };
        }
        Ok(out)
    }
}

fn connect(endpoint: &Endpoint, patience: Patience<'_>) -> Result<TcpStream> {
    let server = endpoint.server();
    let addresses = addresses(&endpoint.address, server, patience)?;
    // Nothing on this path is encrypted, so what was said and the key stay on this computer
    // or its own network.
    ensure!(
        addresses.iter().all(|address| is_near(address.ip())),
        "{server} isn't on your network, so Hex only uses it over https://"
    );
    let mut failed = None;
    for address in addresses {
        patience.check(server)?;
        match TcpStream::connect_timeout(&address, patience.left().min(CONNECT)) {
            Ok(stream) => return Ok(stream),
            Err(error) => failed = Some(error),
        }
    }
    patience.check(server)?;
    Err(anyhow!(match failed.map(|error| error.kind()) {
        Some(io::ErrorKind::ConnectionRefused) =>
            format!("Couldn't reach {server}: nothing answers there"),
        Some(io::ErrorKind::TimedOut) => format!("Couldn't reach {server}: no reply"),
        _ => format!("Couldn't reach {server}"),
    }))
}

/// Where `address` is. `localhost` is this computer whatever a resolver says; another name is
/// looked up on a helper thread, since a lookup can't be told to stop.
fn addresses(address: &WebUrl, server: &str, patience: Patience<'_>) -> Result<Vec<SocketAddr>> {
    let port = address.port;
    let at = |ip: IpAddr| SocketAddr::new(ip, port);
    let v4 = at(Ipv4Addr::LOCALHOST.into());
    let v6 = at(Ipv6Addr::LOCALHOST.into());
    if let Ok(ip) = address.host.parse::<IpAddr>() {
        return Ok(vec![match ip {
            IpAddr::V4(ip) if ip.is_unspecified() => v4,
            IpAddr::V6(ip) if ip.is_unspecified() => v6,
            ip => at(ip),
        }]);
    }
    if address.is_loopback() {
        return Ok(vec![v4, v6]);
    }
    let host = address.host.clone();
    let (found_tx, found_rx) = sync_channel(1);
    std::thread::Builder::new()
        .name("agent-api-lookup".into())
        .spawn(move || {
            let found = (host.as_str(), port)
                .to_socket_addrs()
                .map(Iterator::collect::<Vec<_>>);
            let _ = found_tx.send(found);
        })
        .context("Could not start a lookup")?;
    patience
        .receive(&found_rx, server)?
        .and_then(Result::ok)
        .filter(|found| !found.is_empty())
        .with_context(|| format!("Couldn't reach {server}: its name isn't known"))
}

/// This computer, or an address only its own networks route: private, link-local, or shared
/// (`100.64.0.0/10`, which Tailscale uses).
fn is_near(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => {
            let [a, b, ..] = ip.octets();
            ip.is_loopback()
                || ip.is_private()
                || ip.is_link_local()
                || (a == 100 && (64..128).contains(&b))
        }
        IpAddr::V6(ip) => match ip.to_ipv4_mapped() {
            Some(ip) => is_near(ip.into()),
            None => ip.is_loopback() || ip.is_unique_local() || ip.is_unicast_link_local(),
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn chunks_decode_however_they_are_split() {
        let wire = b"5\r\nhello\r\n7;x=y\r\n, world\r\n0\r\nExpires: never\r\n\r\n";
        for size in 1..wire.len() {
            let mut chunks = Chunks::default();
            let mut out = Vec::new();
            for piece in wire.chunks(size) {
                out.extend(chunks.decode(piece).unwrap());
            }
            assert_eq!(out, b"hello, world", "pieces of {size}");
            assert!(chunks.done());
        }
        assert!(Chunks::default().decode(b"zz\r\n").is_err());
        assert!(Chunks::default().decode(b"1\r\nab\r\n").is_err());
        assert!(
            Chunks::default()
                .decode(b"ffffffffffffffffffff\r\n")
                .is_err()
        );
    }

    #[test]
    fn only_this_computer_and_its_networks_are_near() {
        for near in [
            "127.0.0.1",
            "10.0.0.8",
            "172.16.4.1",
            "192.168.1.20",
            "169.254.0.9",
            "100.100.4.2",
            "::1",
            "fd7a:115c:a1e0::1",
            "fe80::1",
            "::ffff:192.168.1.20",
        ] {
            assert!(is_near(near.parse().unwrap()), "{near}");
        }
        for far in [
            "1.1.1.1",
            "100.128.0.1",
            "172.32.0.1",
            "2606:4700::1111",
            "::ffff:1.1.1.1",
        ] {
            assert!(!is_near(far.parse().unwrap()), "{far}");
        }
    }
}
