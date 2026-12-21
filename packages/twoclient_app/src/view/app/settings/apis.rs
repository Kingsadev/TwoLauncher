use std::time::Duration;

use freya::prelude::*;

use super::settings_page;
use crate::Route;
use crate::components::{IconType, TextInput};
use crate::hooks::{use_debounced, use_dispatch, use_settings_snapshot};
use crate::i18n::t;
use crate::layout::SearchItem;
use crate::view::app::settings::{resettable, section_header, settings_row};

fn normalize(value: &str) -> Option<String> {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_string())
    }
}

#[derive(PartialEq)]
pub struct SettingsApis;

impl Component for SettingsApis {
    fn render(&self) -> impl IntoElement {
        let settings = use_settings_snapshot().settings;
        let dispatch = use_dispatch();

        let modrinth_key = use_state({
            let v = settings.modrinth_api_key.clone().unwrap_or_default();
            move || v
        });
        let curseforge_key = use_state({
            let v = settings.curseforge_api_key.clone().unwrap_or_default();
            move || v
        });
        let custom_api_endpoint = use_state({
            let v = settings.custom_api_endpoint.clone().unwrap_or_default();
            move || v
        });
        let custom_twoclient_backend = use_state({
            let v = settings
                .custom_plus_endpoint
                .clone()
                .or_else(|| settings.custom_meta_url_base.clone())
                .unwrap_or_default();
            move || v
        });
        let settled_twoclient_backend = use_debounced(
            custom_twoclient_backend.read().clone(),
            Duration::from_millis(500),
        );

        let mut first = use_state(|| true);
        let mut backend_ready = use_state(|| false);
        let backend_dispatch = dispatch.clone();
        use_side_effect_with_deps(&settled_twoclient_backend.read().clone(), move |backend| {
            if !*backend_ready.peek() {
                backend_ready.set(true);
                return;
            }
            backend_dispatch.set_twoclient_backend(normalize(backend));
        });
        use_side_effect(move || {
            let modrinth = modrinth_key.read().clone();
            let curseforge = curseforge_key.read().clone();
            let endpoint = custom_api_endpoint.read().clone();
            if *first.peek() {
                first.set(false);
                return;
            }
            dispatch.edit_settings(|settings| {
                settings.modrinth_api_key = normalize(&modrinth);
                settings.curseforge_api_key = normalize(&curseforge);
                settings.custom_api_endpoint = normalize(&endpoint);
            });
        });

        settings_page()
            .child(section_header(t(
                "twoclient.settings.apis.section.providers",
            )))
            .child(settings_row(
                IconType::Key01,
                "Modrinth",
                t("twoclient.settings.apis.modrinth_key.description"),
                resettable(
                    TextInput::new(modrinth_key)
                        .placeholder(t("twoclient.common.optional"))
                        .width(Size::px(220.)),
                    modrinth_key,
                    String::new(),
                ),
            ))
            .child(settings_row(
                IconType::Key01,
                "CurseForge",
                t("twoclient.settings.apis.curseforge_key.description"),
                resettable(
                    TextInput::new(curseforge_key)
                        .placeholder(t("twoclient.common.default"))
                        .width(Size::px(220.)),
                    curseforge_key,
                    String::new(),
                ),
            ))
            .child(section_header(t(
                "twoclient.settings.apis.section.advanced",
            )))
            .child(settings_row(
                IconType::Globe01,
                t("twoclient.settings.apis.custom_endpoint.title"),
                t("twoclient.settings.apis.custom_endpoint.description"),
                resettable(
                    TextInput::new(custom_api_endpoint)
                        .placeholder(t("twoclient.common.default"))
                        .width(Size::px(220.)),
                    custom_api_endpoint,
                    String::new(),
                ),
            ))
            .child(settings_row(
                IconType::Globe01,
                t("twoclient.settings.apis.custom_plus_endpoint.title"),
                t("twoclient.settings.apis.custom_plus_endpoint.description"),
                resettable(
                    TextInput::new(custom_twoclient_backend)
                        .placeholder("https://api.example.com")
                        .width(Size::px(220.)),
                    custom_twoclient_backend,
                    String::new(),
                ),
            ))
            .into_element()
    }
}

inventory::submit! {
    SearchItem {
        id: "apis.modrinth_key",
        icon: IconType::Key01,
        title: "twoclient.layout.search.apis.modrinth_key.title",
        description: "twoclient.settings.apis.modrinth_key.description",
        keywords: &["modrinth", "token", "api key", "pat"],
        route: Route::SettingsApis {},
    }
}

inventory::submit! {
    SearchItem {
        id: "apis.curseforge_key",
        icon: IconType::Key01,
        title: "twoclient.layout.search.apis.curseforge_key.title",
        description: "twoclient.settings.apis.curseforge_key.description",
        keywords: &["curseforge", "api key"],
        route: Route::SettingsApis {},
    }
}

inventory::submit! {
    SearchItem {
        id: "apis.custom_endpoint",
        icon: IconType::Globe01,
        title: "twoclient.settings.apis.custom_endpoint.title",
        description: "twoclient.settings.apis.custom_endpoint.description",
        keywords: &["endpoint", "api", "backend", "url"],
        route: Route::SettingsApis {},
    }
}

inventory::submit! {
    SearchItem {
        id: "apis.custom_plus_endpoint",
        icon: IconType::Globe01,
        title: "twoclient.settings.apis.custom_plus_endpoint.title",
        description: "twoclient.settings.apis.custom_plus_endpoint.description",
        keywords: &["endpoint", "twoclient", "plugin", "cosmetics", "versions", "url"],
        route: Route::SettingsApis {},
    }
}
