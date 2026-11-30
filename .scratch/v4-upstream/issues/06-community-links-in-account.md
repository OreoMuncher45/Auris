# 06 — Move the Discord/Reddit community links into Account & social

Status: done-local (not pushed)
Type: task
Branch: `feat/v4-06-community-in-account`
Source: user request 2026-11-17. Mock-up option B (native rows) approved.

## Comments

**2026-11-17: done locally, commit 1109b656.** The community card is removed from the Settings index. Account & social gains a "Community" group with Discord and Reddit rows (the existing icons; Discord takes the row's contrast tint, Reddit keeps its #FF4500 via a new optional `SettingsRow(iconTint)`). The rows are searchable (discord/reddit/community/beta/bugs/features). They're added to SettingsCatalog, SettingsCatalogTest and docs/SETTINGS_CATALOG.md. Trailing chevron, as on every other settings row; the mock-up's ↗ was not added, to avoid a new icon. Four new English-only strings; translations were left out at the user's request. Perf: removes the gradient card and two Material buttons from the first settings page; no new state or animation (unmeasured). `:app:compileProdDebugKotlin` passes, SettingsCatalogTest passes.

#### Draft PR body
> **feat(settings): Discord and Reddit links move into Account & social**
> The community card leaves the top of the Settings index and becomes a Community group of two plain rows on the Account & social page. The rows can now be found by search; the card was hidden while searching. Less is drawn on the first settings page: no gradient and no buttons. New strings are English only.
