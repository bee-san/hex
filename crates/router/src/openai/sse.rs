//! Server-sent events, as chat completions stream them: `data: {…}` lines, one event each,
//! ended by `data: [DONE]`.

use anyhow::{Result, ensure};

/// What a stream's lines hold, however the reads split them (inside a line, a `\r\n`, or a
/// UTF-8 character).
#[derive(Default)]
pub(super) struct Events {
    line: Vec<u8>,
    data: String,
    /// `[DONE]` came; whatever follows is ignored.
    done: bool,
}

impl Events {
    pub(super) fn done(&self) -> bool {
        self.done
    }

    /// Hands each event completed by `bytes` to `each`.
    pub(super) fn feed(
        &mut self,
        mut bytes: &[u8],
        each: &mut impl FnMut(&str) -> Result<()>,
    ) -> Result<()> {
        while let Some(end) = bytes.iter().position(|&byte| byte == b'\n') {
            self.line.extend_from_slice(&bytes[..end]);
            bytes = &bytes[end + 1..];
            let line = std::mem::take(&mut self.line);
            self.take_line(&line, each)?;
        }
        self.line.extend_from_slice(bytes);
        Ok(())
    }

    /// The end of the stream: a last line or event without its line end still counts.
    pub(super) fn finish(&mut self, each: &mut impl FnMut(&str) -> Result<()>) -> Result<()> {
        let line = std::mem::take(&mut self.line);
        self.take_line(&line, each)?;
        self.take_line(b"", each)
    }

    fn take_line(&mut self, line: &[u8], each: &mut impl FnMut(&str) -> Result<()>) -> Result<()> {
        if self.done {
            return Ok(());
        }
        let line = String::from_utf8_lossy(line);
        let line = line.trim_end_matches('\r');
        if line.is_empty() {
            let data = std::mem::take(&mut self.data);
            return self.event(&data, each);
        }
        // `: comment` (OpenRouter's keep-alives), `event:`, `id:` and `retry:` say nothing.
        let Some(data) = line.strip_prefix("data:") else {
            return Ok(());
        };
        let data = data.strip_prefix(' ').unwrap_or(data);
        if self.data.is_empty() && (is_done(data) || is_whole(data)) {
            // A whole event on its line doesn't wait for the empty line some servers leave out.
            return self.event(data, each);
        }
        if !self.data.is_empty() {
            self.data.push('\n');
        }
        self.data.push_str(data);
        Ok(())
    }

    fn event(&mut self, data: &str, each: &mut impl FnMut(&str) -> Result<()>) -> Result<()> {
        if data.trim().is_empty() {
            return Ok(());
        }
        if is_done(data) {
            self.done = true;
            return Ok(());
        }
        ensure!(is_whole(data), "an event in the answer isn't JSON");
        each(data)
    }
}

fn is_done(data: &str) -> bool {
    data.trim() == "[DONE]"
}

fn is_whole(data: &str) -> bool {
    serde_json::from_str::<serde::de::IgnoredAny>(data).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn events(pieces: &[&[u8]]) -> Result<(Vec<String>, bool)> {
        let mut events = Events::default();
        let mut seen = Vec::new();
        let mut each = |data: &str| {
            seen.push(data.to_owned());
            Ok(())
        };
        for piece in pieces {
            events.feed(piece, &mut each)?;
        }
        events.finish(&mut each)?;
        Ok((seen, events.done()))
    }

    #[test]
    fn events_survive_every_split() {
        let wire = ": hello\r\nevent: x\r\ndata: {\"a\":\"é…\"}\r\n\r\ndata:{\"b\":2}\n\ndata: [DONE]\n\ndata: {\"late\":1}\n\n".as_bytes();
        for size in 1..=wire.len() {
            let pieces: Vec<&[u8]> = wire.chunks(size).collect();
            let (seen, done) = events(&pieces).unwrap();
            assert_eq!(seen, [r#"{"a":"é…"}"#, r#"{"b":2}"#], "pieces of {size}");
            assert!(done);
        }
    }

    #[test]
    fn an_event_may_span_lines_or_lack_its_empty_line() {
        let (seen, done) = events(&[b"data: {\"a\":\ndata: 1}\n\n"]).unwrap();
        assert_eq!((seen, done), (vec!["{\"a\":\n1}".to_owned()], false));
        let (seen, _) = events(&[b"data: {\"a\":1}\ndata: {\"b\":2}\ndata: {\"c\":3}"]).unwrap();
        assert_eq!(seen.len(), 3);
    }

    #[test]
    fn an_event_that_never_becomes_json_is_an_error() {
        assert!(events(&[b"data: {\"a\":\n\n"]).is_err());
        assert_eq!(events(&[b"<html>\n"]).unwrap(), (Vec::new(), false));
    }
}
