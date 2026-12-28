/* Amazon Fire TV: fits the TV screens to the screen and connects them to the app.
   Only in the Fire TV build (the app adds this file); window.CSNative is the app itself. */
(function () {
  if (!window.CSNative) return;
  CS.onFireTV = true;
  document.documentElement.classList.add('firetv');

  // The screens are laid out at 1920×1080; Fire TV reports 960×540 or 1920×1080 to the page.
  var meta = document.querySelector('meta[name=viewport]');
  if (meta) meta.setAttribute('content', 'width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no');
  function fit() {
    var w = window.innerWidth, hgt = window.innerHeight;
    if (!w || !hgt) return;
    var s = Math.min(w / 1920, hgt / 1080);
    document.body.style.transform = 'translate(' + ((w - 1920 * s) / 2) + 'px,' + ((hgt - 1080 * s) / 2) + 'px) scale(' + s + ')';
  }
  window.addEventListener('resize', fit);
  fit();

  function key(code) {
    var e = new KeyboardEvent('keydown', { bubbles: true, cancelable: true });
    Object.defineProperty(e, 'keyCode', { get: function () { return code; } });
    Object.defineProperty(e, 'which', { get: function () { return code; } });
    document.dispatchEvent(e);
  }

  window.CSFire = {
    back: function () { key(CS.KEY.BACK); return true; }   // the remote's Back button
  };

  // "Close Cinestash?" → close the app.
  window.close = function () { window.CSNative.exit(); };
})();
