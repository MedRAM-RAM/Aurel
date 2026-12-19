# Discover (overrides MASTER.md)

MASTER.md was generated for a landing page (rose palette, display fonts) and does not fit an Android media app.
For the app screens:

- Content first: posters (2:3) and backdrops carry the color; chrome stays quiet.
- Colors come from the app's AppTheme roles (follows the user's theme, dark/AMOLED and accent), never raw hex.
  Exceptions: white text over image gradients, IMDb yellow for the rating star.
- Material 3 components (Compose): segmented buttons for the type filter, icon buttons for single actions, a bottom
  sheet for details, snackbars for feedback. Type follows the Material scale in sp.
- One primary action per title: Add (auto-download). Library state is shown as an icon badge, not a text button.
- Bottom bar: five destinations max.
