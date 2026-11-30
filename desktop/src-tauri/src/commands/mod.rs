pub mod chat;
pub mod dice;
pub mod generate;
pub mod media;
pub mod profile;
pub mod review;

pub use chat::*;
pub use dice::*;
pub use generate::*;
#[allow(unused_imports)]
pub use media::*;
pub use profile::*;
#[allow(unused_imports)]
pub(crate) use review::*;

#[cfg(test)]
#[allow(unused_imports)]
use crate::AppState;
use parink_core::memory::ChatMemory;
use parink_core::sheets::{Sheet, TableData};
use parink_core::story::StoryState;
use parink_core::writing;
#[cfg(test)]
#[allow(unused_imports)]
use serde_json::Value;
#[cfg(test)]
#[allow(unused_imports)]
use std::sync::{Arc, Mutex};

pub(crate) fn stringify(error: impl std::fmt::Display) -> String {
    error.to_string()
}

#[derive(Debug, Clone)]
pub(crate) struct FeatureContext {
    pub(crate) user_name: String,
    pub(crate) persona: String,
    pub(crate) preset: Option<parink_core::preset::Preset>,
    pub(crate) memory: ChatMemory,
    pub(crate) cleared_replaced_snapshot: bool,
    pub(crate) stat: Option<serde_json::Value>,
    pub(crate) variables: Option<serde_json::Value>,
    pub(crate) sheets: Vec<Sheet>,
    pub(crate) tables: TableData,
    pub(crate) table_context: Option<String>,
    pub(crate) table_rules: Option<String>,
    pub(crate) mvu_rules: Option<String>,
    pub(crate) profile: crate::workbench::CardProfile,
    pub(crate) story: StoryState,
    pub(crate) skills: Vec<writing::Skill>,
}

#[cfg(test)]
#[path = "../commands_tests.rs"]
mod tests;
