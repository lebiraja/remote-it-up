// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
//! What is being approved, taken from the sudo process itself.
pub struct SudoCall {
    pub command: String,
    /// `sudo -n` must never prompt, and `sudo -S` already brings a password.
    pub skip_phone: bool,
}

pub fn parent_call() -> SudoCall {
    let ppid = unsafe { libc::getppid() };
    let raw = std::fs::read(format!("/proc/{ppid}/cmdline")).unwrap_or_default();
    let args: Vec<String> = raw.split(|b| *b == 0).map(|a| String::from_utf8_lossy(a).into_owned()).collect();
    parse(&args[..args.len().saturating_sub(1)])
}

pub fn parse(args: &[String]) -> SudoCall {
    let mut skip_phone = false;
    let mut it = args.iter().skip(1);
    while let Some(a) = it.next() {
        if a == "--" || !a.starts_with('-') && !a.contains('=') {
            break;
        }
        if a == "--non-interactive" || a == "--stdin" {
            skip_phone = true;
        } else if let Some(flags) = a.strip_prefix('-').filter(|f| !f.starts_with('-')) {
            for (i, c) in flags.char_indices() {
                match c {
                    'n' | 'S' => skip_phone = true,
                    // Options that take a value: the rest of this word, or the next word.
                    'C' | 'D' | 'g' | 'h' | 'p' | 'R' | 'r' | 't' | 'T' | 'U' | 'u' => {
                        if i + 1 == flags.len() {
                            it.next();
                        }
                        break;
                    }
                    _ => {}
                }
            }
        }
    }
    let command = args.iter().map(|a| quote(a)).collect::<Vec<_>>().join(" ");
    SudoCall { command: clip(&command), skip_phone }
}

fn quote(arg: &str) -> String {
    let clean: String = arg.chars().map(|c| {
        // Control, zero-width and text-direction characters could disguise a command.
        let sneaky = c.is_control()
            || matches!(c, '\u{200b}'..='\u{200f}' | '\u{2028}'..='\u{202e}' | '\u{2060}'..='\u{206f}' | '\u{feff}');
        if sneaky { format!("\\u{{{:x}}}", c as u32) } else { c.to_string() }
    }).collect();
    if clean.is_empty() || clean.contains([' ', '\'', '"', ';', '|', '&']) {
        format!("'{}'", clean.replace('\'', "'\\''"))
    } else {
        clean
    }
}

fn clip(s: &str) -> String {
    const MAX: usize = 4000;
    let n = s.chars().count();
    if n <= MAX {
        return s.to_string();
    }
    format!("[TOO LONG TO SHOW IN FULL, {} CHARACTERS HIDDEN] {}", n - MAX, s.chars().take(MAX).collect::<String>())
}

#[cfg(test)]
mod tests {
    use super::*;
    fn p(s: &[&str]) -> SudoCall {
        parse(&s.iter().map(|s| s.to_string()).collect::<Vec<_>>())
    }
    #[test]
    fn skips_only_for_sudos_own_flags() {
        assert!(p(&["sudo", "-n", "true"]).skip_phone);
        assert!(p(&["sudo", "-kS", "true"]).skip_phone);
        assert!(p(&["sudo", "-u", "bob", "-S", "true"]).skip_phone);
        assert!(!p(&["sudo", "pacman", "-S", "vim"]).skip_phone);
        assert!(!p(&["sudo", "-u", "nS", "head", "-n", "1"]).skip_phone);
        assert!(!p(&["sudo", "-unS", "id"]).skip_phone);
        assert!(!p(&["sudo", "--", "-n"]).skip_phone);
    }
    #[test]
    fn disguises_are_made_visible() {
        let c = p(&["sudo", "rm\u{202e}x\u{1b}[2K", "a b"]).command;
        assert_eq!(c, "sudo rm\\u{202e}x\\u{1b}[2K 'a b'");
        assert!(p(&["sudo", &"x".repeat(9000)]).command.starts_with("[TOO LONG"));
    }
}
