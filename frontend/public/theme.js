// Runs before the first paint. It is a separate file so that the CSP needs no
// exception for inline scripts. src/layout/ThemeButton.tsx saves the choice.
(function () {
  var theme = 'light';
  try {
    if (localStorage.getItem('theme') === 'dark') theme = 'dark';
  } catch {
    // The browser blocks localStorage: keep the light theme
  }
  document.documentElement.dataset.theme = theme;
})();
