---
description: Create a Jetpack Compose screen (UiState, ViewModel, Screen) named by the argument
argument-hint: <ScreenName>
---
Create a Compose screen named `$ARGUMENTS`. Query context7 for current Material 3 / Compose signatures only if needed. Files, minimal and clean, no comments or explanations:
1. `${ARGUMENTS}UiState` annotated `@Immutable`.
2. `${ARGUMENTS}ViewModel` exposing `StateFlow<${ARGUMENTS}UiState>`, using `viewModelScope`.
3. `${ARGUMENTS}Screen` Composable separate from the ViewModel (stateless content composable + thin wrapper collecting state). Use `key` in Lazy lists.
Do not build locally; builds run on GitHub Actions.
