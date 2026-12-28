//! A port of the shared Kotlin `:core` module (the same rules as the phones), pure and tested.
pub mod audio_format;
pub mod debug_text;
pub mod duplicates;
pub mod glass;
pub mod hand_queue;
pub mod history_share;
pub mod leveling;
pub mod linked;
pub mod mirror;
pub mod scrobble_rules;
pub mod shuffle;
pub mod stats;
pub mod sync;
pub mod sync_history;
pub mod title_bar;

#[cfg(test)]
mod sync_tests;
