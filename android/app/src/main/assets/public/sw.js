/**
 * Copyright 2018 Google Inc. All Rights Reserved.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// If the loader is already loaded, just stop.
if (!self.define) {
  let registry = {};

  // Used for `eval` and `importScripts` where we can't get script URL by other means.
  // In both cases, it's safe to use a global var because those functions are synchronous.
  let nextDefineUri;

  const singleRequire = (uri, parentUri) => {
    uri = new URL(uri + ".js", parentUri).href;
    return registry[uri] || (
      
        new Promise(resolve => {
          if ("document" in self) {
            const script = document.createElement("script");
            script.src = uri;
            script.onload = resolve;
            document.head.appendChild(script);
          } else {
            nextDefineUri = uri;
            importScripts(uri);
            resolve();
          }
        })
      
      .then(() => {
        let promise = registry[uri];
        if (!promise) {
          throw new Error(`Module ${uri} didn’t register its module`);
        }
        return promise;
      })
    );
  };

  self.define = (depsNames, factory) => {
    const uri = nextDefineUri || ("document" in self ? document.currentScript.src : "") || location.href;
    if (registry[uri]) {
      // Module is already loading or loaded.
      return;
    }
    let exports = {};
    const require = depUri => singleRequire(depUri, uri);
    const specialDeps = {
      module: { uri },
      exports,
      require
    };
    registry[uri] = Promise.all(depsNames.map(
      depName => specialDeps[depName] || require(depName)
    )).then(deps => {
      factory(...deps);
      return exports;
    });
  };
}
define(['./workbox-afac4cd2'], (function (workbox) { 'use strict';

  self.skipWaiting();
  workbox.clientsClaim();
  /**
   * The precacheAndRoute() method efficiently caches and responds to
   * requests for URLs in the manifest.
   * See https://goo.gl/S9QRab
   */
  workbox.precacheAndRoute([{
    "url": "pwa-maskable-512x512.png",
    "revision": "af9a1f4542a8f1160a5ef8ba5d39448a"
  }, {
    "url": "pwa-512x512.png",
    "revision": "4057431fad19a7e9caa6a70517e8ff70"
  }, {
    "url": "pwa-192x192.png",
    "revision": "541ce66345a6df7667c3537bce22688a"
  }, {
    "url": "launch-webapp-badge.svg",
    "revision": "1d857da3195e5ad308c5ac2d0fdd5a8e"
  }, {
    "url": "index.html",
    "revision": "134f88ecc602422a4fda71446f9cf244"
  }, {
    "url": "icon.svg",
    "revision": "7ec90d59071d0af944f32975f9986810"
  }, {
    "url": "icon-512.svg",
    "revision": "f387625a1ace68c954dbb390922b169d"
  }, {
    "url": "icon-192.svg",
    "revision": "47b187045461f5722ea7e75d404cf59a"
  }, {
    "url": "github-hero-banner.svg",
    "revision": "87c48200de7eb80eec5a5214d0ccb697"
  }, {
    "url": "download-apk-badge.svg",
    "revision": "e9cc0d92cc8e20363801b8cf9bf3eb67"
  }, {
    "url": "apple-touch-icon.png",
    "revision": "ea924cee90603e6d4a4a61331e39434e"
  }, {
    "url": "assets/web-rsb4k-bw.js",
    "revision": null
  }, {
    "url": "assets/web-DHAQNjpo.js",
    "revision": null
  }, {
    "url": "assets/web-D0t8yih8.js",
    "revision": null
  }, {
    "url": "assets/vendor-motion-DNzNwbgK.js",
    "revision": null
  }, {
    "url": "assets/vendor-markdown-DlWhhWyK.js",
    "revision": null
  }, {
    "url": "assets/vendor-icons-CMVKP7b7.js",
    "revision": null
  }, {
    "url": "assets/vendor-genai-C0ZQmB0B.js",
    "revision": null
  }, {
    "url": "assets/vendor-firebase-WEcXRABl.js",
    "revision": null
  }, {
    "url": "assets/pcBridgeScript-Dq3jkOMA.js",
    "revision": null
  }, {
    "url": "assets/ort.wasm.bundle.min-DHez3PoD.js",
    "revision": null
  }, {
    "url": "assets/index-zx4V7ee7.css",
    "revision": null
  }, {
    "url": "assets/index-DxLXUGZM.js",
    "revision": null
  }, {
    "url": "assets/googleContacts-oDBQKOI8.js",
    "revision": null
  }, {
    "url": "assets/SettingsSheetContent-Bi4UvBWo.js",
    "revision": null
  }, {
    "url": "assets/RemindersPage-CbCds5fX.js",
    "revision": null
  }, {
    "url": "assets/LiveVoiceMode-Buo3UrAO.js",
    "revision": null
  }, {
    "url": "assets/LiveVisionMode-QAjUhQi4.js",
    "revision": null
  }, {
    "url": "assets/GoogleContactsSheet-DXUHLGkA.js",
    "revision": null
  }, {
    "url": "assets/DesktopTelemetryPanel-CypXqrKQ.js",
    "revision": null
  }, {
    "url": "assets/ClaySelect-BvwUb-Yd.js",
    "revision": null
  }, {
    "url": "assets/ClayControls-DNiIEIpA.js",
    "revision": null
  }, {
    "url": "assets/AutonomousCommunicationSheet-Bzc7B7_Y.js",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261206-154351_Chrome_d570593e.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-174417_JARVIS_AI_Assistant_3e1a916f.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-174359_JARVIS_AI_Assistant_c18bee09.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-174356_JARVIS_AI_Assistant_10d0e2ac.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-163705_Chrome_72e3ec4d.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-120054_Chrome_b0d26bc6.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261205-115000_Chrome_05087d0c.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261204-155557_Chrome_7980e221.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261204-090437_JARVIS_AI_Assistant_5c685dad.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261204-083723_Chrome_c9fa8757.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261204-080929_Package_installer_0e620ae7.png",
    "revision": null
  }, {
    "url": "assets/aistudio/Screenshot_20261203-211713_JARVIS_AI_Assistant_976d5b6f.png",
    "revision": null
  }, {
    "url": "apple-touch-icon.png",
    "revision": "ea924cee90603e6d4a4a61331e39434e"
  }, {
    "url": "icon.svg",
    "revision": "7ec90d59071d0af944f32975f9986810"
  }, {
    "url": "pwa-192x192.png",
    "revision": "541ce66345a6df7667c3537bce22688a"
  }, {
    "url": "pwa-512x512.png",
    "revision": "4057431fad19a7e9caa6a70517e8ff70"
  }, {
    "url": "pwa-maskable-512x512.png",
    "revision": "af9a1f4542a8f1160a5ef8ba5d39448a"
  }, {
    "url": "manifest.webmanifest",
    "revision": "b6edd424b882771de1a6ef4684df46eb"
  }], {});
  workbox.cleanupOutdatedCaches();
  workbox.registerRoute(new workbox.NavigationRoute(workbox.createHandlerBoundToURL("index.html"), {
    denylist: [/^\/api\//, /^\/piper\//, /\.ps1$/i, /\.py$/i]
  }));
  workbox.registerRoute(/^\/piper\/.*/i, new workbox.CacheFirst({
    "cacheName": "local-piper-wasm-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 15,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');
  workbox.registerRoute(/^https:\/\/fonts\.googleapis\.com\/.*/i, new workbox.CacheFirst({
    "cacheName": "google-fonts-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 10,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');
  workbox.registerRoute(/^https:\/\/fonts\.gstatic\.com\/.*/i, new workbox.CacheFirst({
    "cacheName": "gstatic-fonts-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 10,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');
  workbox.registerRoute(/^https:\/\/cdn\.jsdelivr\.net\/npm\/(?:@diffusionstudio\/piper-wasm|onnxruntime-web)@.*/i, new workbox.CacheFirst({
    "cacheName": "piper-wasm-runtime-cache",
    plugins: [new workbox.ExpirationPlugin({
      maxEntries: 20,
      maxAgeSeconds: 31536000
    }), new workbox.CacheableResponsePlugin({
      statuses: [0, 200]
    })]
  }), 'GET');

}));
