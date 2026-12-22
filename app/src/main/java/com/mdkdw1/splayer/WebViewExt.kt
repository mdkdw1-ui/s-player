package com.mdkdw1.splayer

import android.webkit.WebView

fun WebView.injectAudioCaptureScript() {
    val js = """
    (function() {
      try {
        if (window.__splayerInstalled) {
          try { AndroidBridge.onLog('JS: already installed, rescan'); } catch (e) {}
          if (window.__splayerRescan) window.__splayerRescan();
          return;
        }
        window.__splayerInstalled = true;

        var ctx = null;
        var sourceNode = null;
        var processor = null;
        var attachedCount = 0;

        function log(msg) {
          try { AndroidBridge.onLog('JS: ' + msg); } catch (e) {}
        }

        function notifyFound(found) {
          try { AndroidBridge.onVideoFound(found); } catch (e) {}
        }

        function tryAttach(video) {
          if (!video || video.__splayerAttached) return false;
          video.__splayerAttached = true;
          try {
            if (!ctx) ctx = new (window.AudioContext || window.webkitAudioContext)();
            if (ctx.state === 'suspended') ctx.resume();
            sourceNode = ctx.createMediaElementSource(video);
            sourceNode.connect(ctx.destination);

            processor = ctx.createScriptProcessor(4096, 1, 1);
            processor.onaudioprocess = function(e) {
              var input = e.inputBuffer.getChannelData(0);
              var arr = new Array(input.length);
              for (var i = 0; i < input.length; i++) arr[i] = input[i];
              try { AndroidBridge.onAudio(JSON.stringify(arr)); } catch (err) {}
            };
            sourceNode.connect(processor);
            processor.connect(ctx.destination);
            attachedCount++;
            notifyFound(true);
            log('attached #' + attachedCount + ' (paused=' + video.paused + ')');
            return true;
          } catch (e) {
            log('attach failed: ' + e);
            return false;
          }
        }

        window.__splayerAttachAudio = tryAttach;
        function scanAll() {
          var vids = document.querySelectorAll('video');
          notifyFound(vids.length > 0);
          return vids.length > 0;
        }

        function rescan() {
          scanAll();
        }
        window.__splayerRescan = rescan;

        rescan();

        var obs = new MutationObserver(function() { scanAll(); });
        obs.observe(document.documentElement, { childList: true, subtree: true });

        var tries = 0;
        var timer = setInterval(function() {
          tries++;
          rescan();
          if (tries > 10) clearInterval(timer);
        }, 1000);

        window.__splayerSetSpeed = function(s) {
          var els = document.querySelectorAll('video, audio');
          for (var i = 0; i < els.length; i++) els[i].playbackRate = s;
        };

        // ===== 미디어 스트림 URL 감지 (.m3u8 / .mp4 등) → 앱 내 무음 자막 플레이어로 원탭 전환 =====
        try {
          var reportedMedia = {};
          var mediaExtRe = new RegExp('\\.(m3u8|mpd|mp4|m4v|webm|mkv|mov|m4a|mp3|ogg|oga|opus|aac|3gp)$');
          function isMediaStreamUrl(u) {
            if (!u || typeof u !== 'string') return false;
            var s = u.split('#')[0].split('?')[0].toLowerCase();
            if (s.indexOf('http') !== 0) return false;
            return mediaExtRe.test(s);
          }
          function reportMedia(u) {
            if (!isMediaStreamUrl(u)) return;
            if (reportedMedia[u]) return;
            reportedMedia[u] = true;
            try { AndroidBridge.onMediaUrl(u); } catch (e) {}
          }
          function scanMedia() {
            try {
              var els = document.querySelectorAll('video, audio, source');
              for (var i = 0; i < els.length; i++) {
                var el = els[i];
                reportMedia(el.currentSrc || el.src || '');
                if (el.getAttribute) reportMedia(el.getAttribute('src') || '');
              }
              if (window.performance && performance.getEntriesByType) {
                var entries = performance.getEntriesByType('resource');
                for (var k = 0; k < entries.length; k++) reportMedia(entries[k].name || '');
              }
            } catch (e) {}
          }
          window.__splayerScanMedia = scanMedia;
          scanMedia();
          setInterval(scanMedia, 2500);
          log('미디어 URL 감지 활성화');
        } catch (e) {
          log('미디어 URL 감지 실패: ' + e);
        }

        // ===== SPA URL 변경 감지 =====
        try {
          var lastUrl = location.href;
          function reportUrl() {
            if (location.href !== lastUrl) {
              lastUrl = location.href;
              try { AndroidBridge.onUrlChanged(location.href); } catch (e) {}
            }
          }
          var origPush = history.pushState;
          history.pushState = function() {
            origPush.apply(this, arguments);
            reportUrl();
          };
          var origReplace = history.replaceState;
          history.replaceState = function() {
            origReplace.apply(this, arguments);
            reportUrl();
          };
          window.addEventListener('popstate', reportUrl);
          window.addEventListener('hashchange', reportUrl);
          setInterval(reportUrl, 3000);
          log('URL 감지 활성화');
        } catch (e) {
          log('URL 감지 실패: ' + e);
        }
      } catch (globalErr) {
        try { AndroidBridge.onLog('JS FATAL: ' + globalErr); } catch (e) {}
      }
    })();
    """.trimIndent()
    evaluateJavascript(js, null)
}

fun WebView.applyPlaybackSpeed(speed: Float) {
    evaluateJavascript("window.__splayerSetSpeed && window.__splayerSetSpeed($speed);", null)
}
