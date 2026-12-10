//! Cleans each line of standard input with the model in the folder named first: `cargo run --release --example clean -- <folder>`.
use std::io::BufRead;

fn main() {
    let folder = std::env::args().nth(1).expect("the model's folder");
    for line in std::io::stdin().lock().lines() {
        let line = line.unwrap();
        let started = std::time::Instant::now();
        let cleaned = hexcleanup::clean(&folder, &line, false, &[]);
        println!("{cleaned}\t({} ms)", started.elapsed().as_millis());
    }
}
