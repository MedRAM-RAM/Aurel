# HANDOFF: Aurel Server 5.3.0 beta (delete this file and `wip/` before the release commit)

**Objective.** Owner's request (answers in Arabic, short): review and repair the whole app; a first-time user must never leave because
setup failed; new organised design; settings re-ordered (4 tabs, 12 sections); three full-screen setup steps without scrolling; no mixed
Arabic / English texts; service names = function first, program name small. Publish as **beta 5.3.0, versionCode 120094** (pre-release, not stable).
Later order: "استكمل بمفردك عند تجدد الرصيد" = continue alone when the credit is back. An hourly scheduled task (trig_01CTPz6PVXnuRgSg1hsiVwbb) wakes this session; delete it when all is done.

**Branch.** `claude/dreamy-pasteur-rmshck` (all three repos). Push nowhere else, no PR. WIP commits end with `[skip ci]`.

**Done.** Setup (three steps, checks, plain errors), design kit + six looks, home, all service pages, Discover, quality, settings, backup,
install dialogs, update page, notification + quick tile + widgets texts, launch no longer walks through the library.

**Now: task 5, texts.** `wip/all.json` = 805 new English texts in order; `wip/t/<lang>N.txt` = `number|translation` (⏎ = newline).
`wip/tools/apply_new.py <lang…>` writes them into `app/src/main/assets/i18n_<lang>.json` (paths inside point at the scratchpad: copy `wip/` files there or edit `S`).
Arabic is applied. Missing: bn de es fr hi id ja pt ru zh (`I18nDictionariesTest` stays red until all have every Arabic key).

**Then.**
1. Old Arabic wording (مفهرس → مواقع البحث, السيرفر → الخادم, أقران → النظراء, Movies → الأفلام) and keys made dead by the changes.
2. `wip/tools/cands.py` + `untr.py` + `left.py` (needs `TranslateDump.kt` back under `app/src/test/.../tmp/`): what still stays English.
3. Permanent JVM test that every text of the UI calls has an Arabic translation.
4. Adapt `SetupChecksTest` (last assertion of `errorsOfTheInstallersAreRecognised`), `SettingsShots`, `SetupShots` texts.
5. Look at the shots not seen yet (libraries with data, home variants, bars, appearance, Trakt / Stremio pages), 320 dp in Arabic.
6. `THIRD_PARTY_LICENSES.md`: Readex Pro (OFL 1.1). `design-system/aurel/MASTER.md`, `CLAUDE.md` notes.
7. `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:compileDebugJavaWithJavac`, `graphify update .`.
8. Version in `app/build.gradle` + `.github/workflows/apk.yml`, `release_notes.txt`, README "Latest release" line; push without `[skip ci]`;
   wait for the pre-release; give the owner the link and size. Check the newest `build-*` first (another session may use 120094).
9. Site (`Aurel-Dashboard`: `src/i18n.js` `FALLBACK_RELEASE`, `index.html`): only on this branch, tell the owner.
