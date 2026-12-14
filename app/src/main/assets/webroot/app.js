(function () {
    var DEFAULT_THEME = "#A855F7";
    var STORAGE_THEME = "uniqueSelectVoiceRecorder.theme";

    var SUPPORT = {
        btc: { label: "BTC Network (Native SegWit)", address: "bc1q7r5hnwsxkz9krrekkwvs0xalapumsjca27su4j" },
        bnb: { label: "BNB Smart Chain (BEP20)", address: "0x5a696aa4e9d9a83b25198151cf37a5c8c4621f34" },
        polygon: { label: "Polygon Network (POL / MATIC)", address: "0x5a696aa4e9d9a83b25198151cf37a5c8c4621f34" },
        ethereum: { label: "Ethereum Network (ERC20)", address: "0x5a696aa4e9d9a83b25198151cf37a5c8c4621f34" },
        usdc: { label: "USDC · Ethereum / Polygon / BNB", address: "0x5a696aa4e9d9a83b25198151cf37a5c8c4621f34" },
        usdt: { label: "USDT · Ethereum / Polygon / BNB", address: "0x5a696aa4e9d9a83b25198151cf37a5c8c4621f34" }
    };

    var SOURCE_LABELS = {
        mic: "Mic",
        voice: "Voice",
        camcorder: "Room",
        unprocessed: "Raw"
    };

    var SOURCE_ORDER = ["mic", "voice", "camcorder", "unprocessed"];
    var FORMAT_ORDER = ["m4a", "wav", "3gp"];
    var SPEED_STEPS = [1.0, 1.25, 1.5, 2.0, 0.5, 0.75];

    var activeAccentHex = DEFAULT_THEME;
    var activeFilter = "all";
    var searchQuery = "";
    var activeDetailId = "";
    var seekingActive = false;
    var confirmAction = null;
    var toastTimer = 0;

    var appData = {
        hasMic: true,
        recordings: [],
        usedBytes: 0,
        freeBytes: 0,
        settings: {
            format: "m4a",
            sampleRate: 48000,
            bitrate: 128000,
            channels: 1,
            source: "mic",
            keepScreenOn: true,
            autoExport: false
        },
        state: {
            recState: "IDLE",
            recElapsedMs: 0,
            liveLevel: 0,
            liveDb: -60,
            canPause: true,
            liveBookmarks: [],
            liveWave: [],
            playState: "IDLE",
            playId: "",
            playTitle: "",
            playDurationMs: 0,
            playPositionMs: 0,
            playSpeed: 1.0,
            speedSupported: true
        }
    };

    function $(id) {
        return document.getElementById(id);
    }

    function pad2(n) {
        return (n < 10 ? "0" : "") + n;
    }

    function formatClock(ms, showTenths) {
        var totalMs = Math.max(0, Number(ms) || 0);
        var totalSec = Math.floor(totalMs / 1000);
        var h = Math.floor(totalSec / 3600);
        var m = Math.floor((totalSec % 3600) / 60);
        var s = totalSec % 60;
        var base = h > 0 ? (h + ":" + pad2(m) + ":" + pad2(s)) : (pad2(m) + ":" + pad2(s));
        if (showTenths) {
            var t = Math.floor((totalMs % 1000) / 100);
            return base + "." + t;
        }
        return base;
    }

    function formatBytes(bytes) {
        var b = Number(bytes) || 0;
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return (b / 1024).toFixed(1) + " KB";
        if (b < 1024 * 1024 * 1024) return (b / (1024 * 1024)).toFixed(1) + " MB";
        return (b / (1024 * 1024 * 1024)).toFixed(2) + " GB";
    }

    function formatDateShort(ts) {
        var d = new Date(Number(ts) || 0);
        var months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
        var h = d.getHours();
        var am = h >= 12 ? "PM" : "AM";
        var h12 = h % 12 || 12;
        return months[d.getMonth()] + " " + d.getDate() + " · " + h12 + ":" + pad2(d.getMinutes()) + " " + am;
    }

    function validHex(value) {
        var hex = (value || "").replace(/\s/g, "");
        if (hex && hex.charAt(0) !== "#") hex = "#" + hex;
        return /^#[0-9a-fA-F]{6}$/.test(hex) ? hex.toUpperCase() : null;
    }

    function applyTheme(value, save) {
        var hex = validHex(value);
        if (!hex) return false;
        activeAccentHex = hex;
        var r = parseInt(hex.substr(1, 2), 16);
        var g = parseInt(hex.substr(3, 2), 16);
        var b = parseInt(hex.substr(5, 2), 16);
        var lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
        var onColor = lum > 0.58 ? "#0b0e17" : "#FFFFFF";

        var style = $("dynamicTheme");
        if (!style) {
            style = document.createElement("style");
            style.id = "dynamicTheme";
            document.getElementsByTagName("head")[0].appendChild(style);
        }

        style.textContent =
            ".accent-text,.brand-icon,.bottom-opt-btn svg,.crypto-coin-badge,.bm-chip-jump,.trim-range-label{color:" + hex + "!important;}" +
            ".accent-fill,.tab-badge,.clip-row.is-playing .clip-play-btn,.mini-play-btn,.last-clip-play,.btn-transport-primary,.btn-transport-save,.btn-quick-new,.btn-primary-compact,.btn-modal-save{background-color:" + hex + "!important;border-color:" + hex + "!important;color:" + onColor + "!important;}" +
            ".state-ready,.chip-accent,.filter-chip.active,.about-ver,.about-icon-badge,.detail-cat-badge,.btn-copy-crypto,.btn-grant-mini,.btn-live-mark,.btn-mini-accent,.bm-pill,.clip-bm-pill{background-color:rgba(" + r + "," + g + "," + b + ",0.16)!important;border-color:rgba(" + r + "," + g + "," + b + ",0.42)!important;color:" + hex + "!important;}" +
            ".clip-row.is-playing,.compact-input:focus,.compact-select:focus{border-color:" + hex + "!important;}" +
            ".switch-mini input:checked + .slider-mini{background-color:" + hex + "!important;}" +
            ".mini-seek{accent-color:" + hex + "!important;}";

        if ($("themePreview")) $("themePreview").style.backgroundColor = hex;
        if ($("themeHex")) $("themeHex").value = hex;

        if (save) {
            try { localStorage.setItem(STORAGE_THEME, hex); } catch (ignored) {}
            if (window.AndroidRecorder && window.AndroidRecorder.saveThemeColor) {
                window.AndroidRecorder.saveThemeColor(hex);
            }
        }
        drawWaveform();
        return true;
    }

    function showToast(msg) {
        var t = $("toast");
        t.textContent = msg;
        t.className = "toast show";
        window.clearTimeout(toastTimer);
        toastTimer = window.setTimeout(function () {
            t.className = "toast";
        }, 2200);
    }
    window.showToast = showToast;

    function openModal(id) {
        var el = $(id);
        if (!el) return;
        el.style.display = "flex";
        if (window.AndroidRecorder && window.AndroidRecorder.setModalOpen) {
            window.AndroidRecorder.setModalOpen(true);
        }
    }

    function closeModal(id) {
        var el = $(id);
        if (!el) return;
        el.style.display = "none";
        var anyOpen = false;
        var modals = document.querySelectorAll(".modal-overlay");
        for (var i = 0; i < modals.length; i++) {
            if (modals[i].style.display !== "none") {
                anyOpen = true;
                break;
            }
        }
        if (!anyOpen && window.AndroidRecorder && window.AndroidRecorder.setModalOpen) {
            window.AndroidRecorder.setModalOpen(false);
        }
    }

    window.closeTopModal = function () {
        var ids = ["confirmModal", "detailModal", "themeModal", "aboutModal"];
        for (var i = 0; i < ids.length; i++) {
            var m = $(ids[i]);
            if (m && m.style.display !== "none") {
                closeModal(ids[i]);
                return;
            }
        }
    };

    function switchTab(tabId) {
        var panels = document.querySelectorAll(".tab-panel");
        for (var i = 0; i < panels.length; i++) {
            panels[i].className = panels[i].id === tabId ? "tab-panel active" : "tab-panel";
        }
        var btns = document.querySelectorAll(".tab-btn");
        for (var j = 0; j < btns.length; j++) {
            btns[j].className = btns[j].getAttribute("data-tab") === tabId ? "tab-btn active" : "tab-btn";
        }
        if (tabId === "tab-record") {
            window.setTimeout(drawWaveform, 30);
        }
    }

    function loadSnapshot() {
        if (!window.AndroidRecorder || !window.AndroidRecorder.getSnapshot) return;
        try {
            var parsed = JSON.parse(window.AndroidRecorder.getSnapshot());
            appData.hasMic = parsed.hasMic !== false;
            appData.recordings = parsed.recordings || [];
            appData.usedBytes = Number(parsed.usedBytes || 0);
            appData.freeBytes = Number(parsed.freeBytes || 0);
            if (parsed.settings) appData.settings = parsed.settings;
            if (parsed.state && parsed.state.recState) appData.state = parsed.state;
        } catch (ignored) {}
        renderAll();
    }

    window.refreshAll = function () {
        loadSnapshot();
    };

    window.onNativeState = function (st) {
        if (!st) return;
        appData.state = st;
        renderHeroAndRecorder();
        renderMiniPlayer();
        if (activeDetailId && $("detailModal").style.display !== "none") {
            var bmBtn = $("btnDetailAddMark");
            if (bmBtn) {
                bmBtn.disabled = st.playId !== activeDetailId || st.playState === "IDLE";
            }
        }
    };

    window.onNativeSaved = function (item) {
        $("recTitleInput").value = "";
        showToast("Saved: " + (item && item.title ? item.title : "Recording"));
        loadSnapshot();
    };

    function renderAll() {
        renderHeroAndRecorder();
        renderRecordingsList();
        renderMiniPlayer();
        renderStudioSettings();
    }

    function renderHeroAndRecorder() {
        var st = appData.state;
        var cfg = appData.settings;
        var recState = st.recState || "IDLE";
        var playState = st.playState || "IDLE";

        var pill = $("heroStatePill");
        var mainTitle = $("heroMainTitle");
        var rightBadge = $("heroRightBadge");
        var grantBtn = $("btnGrantMic");

        if (!appData.hasMic && recState === "IDLE") {
            grantBtn.style.display = "inline-block";
            rightBadge.style.display = "none";
        } else {
            grantBtn.style.display = "none";
            rightBadge.style.display = "inline-block";
        }

        if (recState === "RECORDING") {
            pill.className = "state-pill state-rec";
            pill.textContent = "REC";
            mainTitle.textContent = formatClock(st.recElapsedMs, true);
            rightBadge.textContent = (st.liveDb || -60) + " dB";
        } else if (recState === "PAUSED") {
            pill.className = "state-pill state-paused";
            pill.textContent = "PAUSED";
            mainTitle.textContent = formatClock(st.recElapsedMs, true);
            rightBadge.textContent = "Paused";
        } else if (playState === "PLAYING" || playState === "PAUSED") {
            pill.className = "state-pill state-ready";
            pill.textContent = playState === "PLAYING" ? "PLAYING" : "PAUSED";
            mainTitle.textContent = st.playTitle || "Playing";
            rightBadge.textContent = formatClock(st.playPositionMs, false);
        } else {
            pill.className = "state-pill state-ready";
            pill.textContent = "READY";
            mainTitle.textContent = "00:00.0";
            rightBadge.textContent = appData.hasMic ? "Mic Ready" : "No Mic";
        }

        var fmtUp = (cfg.format || "m4a").toUpperCase();
        var srLabel = cfg.sampleRate === 44100 ? "44.1k" : Math.round((cfg.sampleRate || 48000) / 1000) + "k";
        $("chipProfile").textContent = fmtUp + " · " + srLabel;
        $("chipClips").textContent = appData.recordings.length + (appData.recordings.length === 1 ? " Clip" : " Clips");
        $("chipUsed").textContent = formatBytes(appData.usedBytes);
        $("tabClipsBadge").textContent = String(appData.recordings.length);

        // Record tab UI
        $("waveBigTimer").textContent = formatClock(st.recElapsedMs || 0, false);
        $("waveDbPill").textContent = (recState === "RECORDING" ? (st.liveDb || -60) : -60) + " dB";
        $("waveModeLabel").textContent = recState === "RECORDING" ? "CAPTURING AUDIO" : (recState === "PAUSED" ? "CAPTURE PAUSED" : "LIVE WAVEFORM");

        var markBtn = $("btnLiveMark");
        var liveMarks = st.liveBookmarks || [];
        markBtn.disabled = recState === "IDLE";
        $("liveMarkText").textContent = liveMarks.length > 0 ? ("Mark (" + liveMarks.length + ")") : "Mark";

        var bmStrip = $("liveBookmarkStrip");
        while (bmStrip.firstChild) bmStrip.removeChild(bmStrip.firstChild);
        if (liveMarks.length === 0) {
            var hint = document.createElement("span");
            hint.className = "bm-hint";
            hint.textContent = recState === "IDLE"
                ? "Tap Record to start capturing high-clarity audio"
                : "Tap Mark to flag important timestamps";
            bmStrip.appendChild(hint);
        } else {
            var startIdx = Math.max(0, liveMarks.length - 4);
            for (var i = startIdx; i < liveMarks.length; i++) {
                var p = document.createElement("span");
                p.className = "bm-pill";
                p.textContent = "⚑ " + formatClock(liveMarks[i].timeMs, false);
                bmStrip.appendChild(p);
            }
        }

        // Transport rows
        if (recState === "IDLE") {
            $("transportIdleRow").style.display = "flex";
            $("transportActiveRow").style.display = "none";
            $("quickSourceLabel").textContent = SOURCE_LABELS[cfg.source] || "Mic";
            $("quickFormatLabel").textContent = fmtUp;

            if (appData.recordings.length > 0) {
                var latest = appData.recordings[0];
                $("lastClipBar").style.display = "flex";
                $("lastClipName").textContent = latest.title || "Recording";
                $("lastClipMeta").textContent = formatClock(latest.durationMs, false) + " · " + (latest.format || "m4a").toUpperCase();
                var isLatestPlaying = playState === "PLAYING" && st.playId === latest.id;
                $("btnLastClipPlay").textContent = isLatestPlaying ? "❚❚" : "▶";
            } else {
                $("lastClipBar").style.display = "none";
            }
        } else {
            $("transportIdleRow").style.display = "none";
            $("transportActiveRow").style.display = "flex";
            $("lastClipBar").style.display = "none";
            var pauseBtn = $("btnPauseResumeRec");
            pauseBtn.disabled = !st.canPause;
            if (recState === "PAUSED") {
                $("pauseResumeIcon").textContent = "▶";
                $("pauseResumeLabel").textContent = "Resume";
            } else {
                $("pauseResumeIcon").textContent = "❚❚";
                $("pauseResumeLabel").textContent = "Pause";
            }
        }

        drawWaveform();
    }

    function drawWaveform() {
        var canvas = $("waveCanvas");
        if (!canvas) return;
        var rect = canvas.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return;

        var dpr = window.devicePixelRatio || 1;
        var w = Math.round(rect.width * dpr);
        var h = Math.round(rect.height * dpr);
        if (canvas.width !== w || canvas.height !== h) {
            canvas.width = w;
            canvas.height = h;
        }

        var ctx = canvas.getContext("2d");
        ctx.clearRect(0, 0, w, h);

        var st = appData.state || {};
        var recState = st.recState || "IDLE";
        var wave = st.liveWave || [];
        var barCount = 42;
        var gap = Math.max(2 * dpr, w * 0.008);
        var barW = (w - gap * (barCount - 1)) / barCount;
        var midY = h * 0.5;

        // Center baseline
        ctx.fillStyle = "rgba(59, 70, 97, 0.45)";
        ctx.fillRect(0, midY - dpr * 0.5, w, dpr);

        for (var i = 0; i < barCount; i++) {
            var val;
            if (recState === "IDLE") {
                var idlePattern = [12, 18, 28, 16, 34, 22, 14, 26, 38, 20, 15, 30, 24, 14];
                val = idlePattern[i % idlePattern.length];
            } else {
                var offset = barCount - wave.length;
                var idx = i - offset;
                val = idx >= 0 ? Number(wave[idx] || 6) : 6;
            }
            var barH = Math.max(4 * dpr, (val / 100) * (h * 0.84));
            var x = i * (barW + gap);
            var y = midY - barH * 0.5;

            if (recState === "IDLE") {
                ctx.fillStyle = "rgba(107, 114, 128, 0.35)";
            } else if (recState === "PAUSED") {
                ctx.fillStyle = "rgba(251, 191, 36, 0.65)";
            } else {
                ctx.fillStyle = val > 85 ? "#f87171" : activeAccentHex;
            }
            ctx.fillRect(x, y, Math.max(2, barW), barH);
        }
    }

    function filteredRecordings() {
        var list = appData.recordings || [];
        var q = searchQuery.toLowerCase().trim();
        var out = [];
        for (var i = 0; i < list.length; i++) {
            var item = list[i];
            if (activeFilter === "starred" && !item.starred) continue;
            if (activeFilter === "m4a" && (item.format || "").toLowerCase() !== "m4a") continue;
            if (activeFilter === "wav" && (item.format || "").toLowerCase() !== "wav") continue;
            if (q) {
                var t = (item.title || "").toLowerCase();
                var f = (item.format || "").toLowerCase();
                if (t.indexOf(q) < 0 && f.indexOf(q) < 0) continue;
            }
            out.push(item);
        }
        return out;
    }

    function renderRecordingsList() {
        var container = $("recordingsList");
        while (container.firstChild) container.removeChild(container.firstChild);

        var items = filteredRecordings();
        $("listShowingCount").textContent = String(items.length);

        if (items.length === 0) {
            var empty = document.createElement("div");
            empty.className = "empty-state-box";
            var g = document.createElement("div");
            g.className = "empty-glyph";
            g.textContent = "◌";
            var t = document.createElement("div");
            t.className = "empty-title";
            t.textContent = appData.recordings.length === 0
                ? "No recordings yet. Record or import audio."
                : "No recordings match your filter.";
            empty.appendChild(g);
            empty.appendChild(t);
            container.appendChild(empty);
            return;
        }

        var st = appData.state || {};
        for (var i = 0; i < items.length; i++) {
            (function (item) {
                var isCurrent = st.playId === item.id && st.playState !== "IDLE";
                var isPlaying = isCurrent && st.playState === "PLAYING";

                var row = document.createElement("div");
                row.className = "clip-row" + (isCurrent ? " is-playing" : "");

                var playBtn = document.createElement("button");
                playBtn.type = "button";
                playBtn.className = "clip-play-btn";
                playBtn.textContent = isPlaying ? "❚❚" : "▶";
                playBtn.addEventListener("click", function (e) {
                    e.stopPropagation();
                    togglePlayItem(item.id);
                });

                var main = document.createElement("div");
                main.className = "clip-main";
                main.addEventListener("click", function () {
                    openDetailModal(item.id);
                });

                var titleLine = document.createElement("div");
                titleLine.className = "clip-title-line";
                var titleEl = document.createElement("span");
                titleEl.className = "clip-title";
                titleEl.textContent = item.title || "Recording";
                titleLine.appendChild(titleEl);

                var subLine = document.createElement("div");
                subLine.className = "clip-sub-line";
                var fmtBadge = document.createElement("span");
                fmtBadge.className = "clip-fmt-pill";
                fmtBadge.textContent = (item.format || "m4a").toUpperCase();
                var metaText = document.createElement("span");
                metaText.textContent = formatClock(item.durationMs, false) + " · " + formatBytes(item.sizeBytes) + " · " + formatDateShort(item.createdAt);
                subLine.appendChild(fmtBadge);
                subLine.appendChild(metaText);

                var marks = item.bookmarks || [];
                if (marks.length > 0) {
                    var bmBadge = document.createElement("span");
                    bmBadge.className = "clip-bm-pill";
                    bmBadge.textContent = "⚑ " + marks.length;
                    subLine.appendChild(bmBadge);
                }

                main.appendChild(titleLine);
                main.appendChild(subLine);

                var actions = document.createElement("div");
                actions.className = "clip-actions";

                var starBtn = document.createElement("button");
                starBtn.type = "button";
                starBtn.className = "clip-star-btn" + (item.starred ? " starred" : "");
                starBtn.textContent = item.starred ? "★" : "☆";
                starBtn.addEventListener("click", function (e) {
                    e.stopPropagation();
                    if (window.AndroidRecorder && window.AndroidRecorder.toggleStar) {
                        window.AndroidRecorder.toggleStar(item.id);
                        loadSnapshot();
                    }
                });

                var moreBtn = document.createElement("button");
                moreBtn.type = "button";
                moreBtn.className = "clip-more-btn";
                moreBtn.textContent = "•••";
                moreBtn.addEventListener("click", function (e) {
                    e.stopPropagation();
                    openDetailModal(item.id);
                });

                actions.appendChild(starBtn);
                actions.appendChild(moreBtn);

                row.appendChild(playBtn);
                row.appendChild(main);
                row.appendChild(actions);
                container.appendChild(row);
            })(items[i]);
        }
    }

    function renderMiniPlayer() {
        var st = appData.state || {};
        var card = $("miniPlayerCard");
        if (!st.playState || st.playState === "IDLE") {
            card.style.display = "none";
            return;
        }
        card.style.display = "block";
        $("miniTitle").textContent = st.playTitle || "Recording";
        var dur = Math.max(1, Number(st.playDurationMs || 1));
        var pos = Math.max(0, Math.min(dur, Number(st.playPositionMs || 0)));
        $("miniTime").textContent = formatClock(pos, false) + " / " + formatClock(dur, false);
        if (!seekingActive) {
            $("miniSeek").value = String(Math.round((pos / dur) * 1000));
        }
        $("btnMiniToggle").textContent = st.playState === "PLAYING" ? "❚❚" : "▶";
        var spd = Number(st.playSpeed || 1.0);
        $("btnMiniSpeed").textContent = spd + "x";
        $("btnMiniSpeed").style.display = st.speedSupported === false ? "none" : "inline-block";
    }

    function renderStudioSettings() {
        var cfg = appData.settings || {};
        $("cfgFormat").value = cfg.format || "m4a";
        $("cfgSampleRate").value = String(cfg.sampleRate || 48000);
        $("cfgBitrate").value = String(cfg.bitrate || 128000);
        $("cfgChannels").value = String(cfg.channels || 1);
        $("cfgSource").value = cfg.source || "mic";
        $("cfgKeepScreen").checked = cfg.keepScreenOn !== false;
        $("cfgAutoExport").checked = !!cfg.autoExport;

        var isM4a = (cfg.format || "m4a") === "m4a";
        $("cfgBitrate").disabled = !isM4a;
        $("cfgSampleRate").disabled = (cfg.format || "m4a") === "3gp";
        $("cfgChannels").disabled = (cfg.format || "m4a") === "3gp";

        $("studioCount").textContent = String(appData.recordings.length);
        $("studioUsed").textContent = formatBytes(appData.usedBytes);
        $("studioFree").textContent = appData.freeBytes > 0 ? formatBytes(appData.freeBytes) : "--";
    }

    function pushStudioSettings() {
        var next = {
            format: $("cfgFormat").value,
            sampleRate: parseInt($("cfgSampleRate").value, 10) || 48000,
            bitrate: parseInt($("cfgBitrate").value, 10) || 128000,
            channels: parseInt($("cfgChannels").value, 10) || 1,
            source: $("cfgSource").value,
            keepScreenOn: $("cfgKeepScreen").checked,
            autoExport: $("cfgAutoExport").checked
        };
        appData.settings = next;
        if (window.AndroidRecorder && window.AndroidRecorder.saveSettings) {
            window.AndroidRecorder.saveSettings(JSON.stringify(next));
        }
        renderStudioSettings();
        renderHeroAndRecorder();
    }

    function togglePlayItem(id) {
        if (!window.AndroidRecorder) return;
        var st = appData.state || {};
        if (st.playId === id && st.playState === "PLAYING") {
            window.AndroidRecorder.pausePlayback();
        } else if (st.playId === id && st.playState === "PAUSED") {
            window.AndroidRecorder.resumePlayback();
        } else {
            window.AndroidRecorder.playClip(id, 0);
        }
    }

    function findClipById(id) {
        for (var i = 0; i < appData.recordings.length; i++) {
            if (appData.recordings[i].id === id) return appData.recordings[i];
        }
        return null;
    }

    function openDetailModal(id) {
        var item = findClipById(id);
        if (!item) return;
        activeDetailId = id;

        $("detailFmtBadge").textContent = (item.format || "m4a").toUpperCase();
        $("detailSizePill").textContent = formatBytes(item.sizeBytes);
        $("detailTitleInput").value = item.title || "";
        $("btnDetailStar").className = "btn-star-modal" + (item.starred ? " starred" : "");

        var metaBox = $("detailMetaBox");
        while (metaBox.firstChild) metaBox.removeChild(metaBox.firstChild);
        var rows = [
            ["Duration", formatClock(item.durationMs, false)],
            ["Recorded", formatDateShort(item.createdAt)],
            ["Quality", Math.round((item.sampleRate || 48000) / 1000) + " kHz · " + ((item.channels || 1) === 2 ? "Stereo" : "Mono")],
            ["File", item.fileName || ""]
        ];
        for (var i = 0; i < rows.length; i++) {
            var r = document.createElement("div");
            r.className = "detail-meta-row";
            var k = document.createElement("span");
            k.className = "detail-meta-key";
            k.textContent = rows[i][0];
            var v = document.createElement("span");
            v.className = "detail-meta-val";
            v.textContent = rows[i][1];
            r.appendChild(k);
            r.appendChild(v);
            metaBox.appendChild(r);
        }

        renderDetailBookmarks(item);

        var totalSec = Math.max(1, Math.floor((Number(item.durationMs) || 1000) / 1000));
        var fmt = (item.format || "").toLowerCase();
        var trimSupported = (fmt === "m4a" || fmt === "wav") && totalSec >= 2;
        $("trimSection").style.display = trimSupported ? "block" : "none";
        $("trimStartInput").max = String(totalSec - 1);
        $("trimEndInput").max = String(totalSec);
        $("trimStartInput").value = "0";
        $("trimEndInput").value = String(totalSec);
        updateTrimLabel();

        var st = appData.state || {};
        $("btnDetailAddMark").disabled = st.playId !== id || st.playState === "IDLE";

        openModal("detailModal");
    }

    function renderDetailBookmarks(item) {
        var box = $("detailBookmarksList");
        while (box.firstChild) box.removeChild(box.firstChild);
        var marks = item.bookmarks || [];
        if (marks.length === 0) {
            var none = document.createElement("span");
            none.className = "bm-hint";
            none.textContent = "No bookmarks yet. Play clip to add markers.";
            box.appendChild(none);
            return;
        }
        for (var i = 0; i < marks.length; i++) {
            (function (m) {
                var chip = document.createElement("span");
                chip.className = "bm-chip-row";
                var jumpBtn = document.createElement("button");
                jumpBtn.type = "button";
                jumpBtn.className = "bm-chip-jump";
                jumpBtn.textContent = "▶ " + formatClock(m.timeMs, false);
                jumpBtn.addEventListener("click", function () {
                    if (window.AndroidRecorder && window.AndroidRecorder.playClip) {
                        window.AndroidRecorder.playClip(item.id, Number(m.timeMs || 0));
                    }
                });
                var delBtn = document.createElement("button");
                delBtn.type = "button";
                delBtn.className = "bm-chip-del";
                delBtn.textContent = "×";
                delBtn.addEventListener("click", function () {
                    if (window.AndroidRecorder && window.AndroidRecorder.removeBookmark) {
                        var res = window.AndroidRecorder.removeBookmark(item.id, m.id);
                        if (res) {
                            try {
                                var updated = JSON.parse(res);
                                renderDetailBookmarks(updated);
                                loadSnapshot();
                            } catch (ignored) {}
                        }
                    }
                });
                chip.appendChild(jumpBtn);
                chip.appendChild(delBtn);
                box.appendChild(chip);
            })(marks[i]);
        }
    }

    function updateTrimLabel() {
        var s = Math.max(0, parseInt($("trimStartInput").value, 10) || 0);
        var e = Math.max(s + 1, parseInt($("trimEndInput").value, 10) || 1);
        $("trimRangeLabel").textContent = formatClock(s * 1000, false) + " – " + formatClock(e * 1000, false);
    }

    function openConfirm(title, msg, onConfirm) {
        $("confirmTitle").textContent = title;
        $("confirmMessage").textContent = msg;
        confirmAction = onConfirm;
        openModal("confirmModal");
    }

    function updateSupportAddress() {
        var coin = $("selectCryptoCoin").value;
        var entry = SUPPORT[coin] || SUPPORT.btc;
        $("cryptoBadge").textContent = entry.label;
        $("cryptoAddressDisplay").textContent = entry.address;
    }

    function bindEvents() {
        // Tabs
        var tabBtns = document.querySelectorAll(".tab-btn");
        for (var i = 0; i < tabBtns.length; i++) {
            tabBtns[i].addEventListener("click", function () {
                switchTab(this.getAttribute("data-tab"));
            });
        }

        // Modal close buttons & backdrop
        var closeBtns = document.querySelectorAll("[data-close]");
        for (var j = 0; j < closeBtns.length; j++) {
            closeBtns[j].addEventListener("click", function () {
                closeModal(this.getAttribute("data-close"));
            });
        }
        var overlays = document.querySelectorAll(".modal-overlay");
        for (var k = 0; k < overlays.length; k++) {
            overlays[k].addEventListener("click", function (e) {
                if (e.target === this) closeModal(this.id);
            });
        }

        // Mic permission button
        $("btnGrantMic").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.requestMicPermission) {
                window.AndroidRecorder.requestMicPermission();
            }
        });

        // Record tab transport
        $("btnStartRec").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.startRecording) {
                window.AndroidRecorder.startRecording($("recTitleInput").value || "");
            }
        });

        $("btnPauseResumeRec").addEventListener("click", function () {
            if (!window.AndroidRecorder) return;
            if (appData.state.recState === "PAUSED") {
                window.AndroidRecorder.resumeRecording();
            } else {
                window.AndroidRecorder.pauseRecording();
            }
        });

        $("btnSaveRec").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.stopRecording) {
                window.AndroidRecorder.stopRecording();
            }
        });

        $("btnDiscardRec").addEventListener("click", function () {
            openConfirm("Discard Recording", "Discard the current unsaved recording?", function () {
                if (window.AndroidRecorder && window.AndroidRecorder.discardRecording) {
                    window.AndroidRecorder.discardRecording();
                }
            });
        });

        $("btnLiveMark").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.addLiveBookmark) {
                window.AndroidRecorder.addLiveBookmark("");
                showToast("Bookmark added");
            }
        });

        $("btnQuickSource").addEventListener("click", function () {
            var cur = appData.settings.source || "mic";
            var idx = SOURCE_ORDER.indexOf(cur);
            var next = SOURCE_ORDER[(idx + 1) % SOURCE_ORDER.length];
            $("cfgSource").value = next;
            pushStudioSettings();
            showToast("Input: " + (SOURCE_LABELS[next] || next));
        });

        $("btnQuickFormat").addEventListener("click", function () {
            var cur = appData.settings.format || "m4a";
            var idx = FORMAT_ORDER.indexOf(cur);
            var next = FORMAT_ORDER[(idx + 1) % FORMAT_ORDER.length];
            $("cfgFormat").value = next;
            pushStudioSettings();
            showToast("Format: " + next.toUpperCase());
        });

        $("btnLastClipPlay").addEventListener("click", function () {
            if (appData.recordings.length > 0) {
                togglePlayItem(appData.recordings[0].id);
            }
        });
        $("btnLastClipOpen").addEventListener("click", function () {
            if (appData.recordings.length > 0) {
                openDetailModal(appData.recordings[0].id);
            }
        });

        // Mini player controls
        $("btnMiniToggle").addEventListener("click", function () {
            if (!window.AndroidRecorder) return;
            if (appData.state.playState === "PLAYING") {
                window.AndroidRecorder.pausePlayback();
            } else {
                window.AndroidRecorder.resumePlayback();
            }
        });
        $("btnMiniBack5").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.seekPlayback) {
                var pos = Math.max(0, Number(appData.state.playPositionMs || 0) - 5000);
                window.AndroidRecorder.seekPlayback(pos);
            }
        });
        $("btnMiniFwd5").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.seekPlayback) {
                var pos = Math.min(Number(appData.state.playDurationMs || 0), Number(appData.state.playPositionMs || 0) + 5000);
                window.AndroidRecorder.seekPlayback(pos);
            }
        });
        $("btnMiniSpeed").addEventListener("click", function () {
            if (!window.AndroidRecorder || !window.AndroidRecorder.setPlaybackSpeed) return;
            var cur = Number(appData.state.playSpeed || 1.0);
            var idx = SPEED_STEPS.indexOf(cur);
            var next = SPEED_STEPS[(idx + 1) % SPEED_STEPS.length];
            window.AndroidRecorder.setPlaybackSpeed(next);
        });
        $("btnMiniStop").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.stopPlayback) {
                window.AndroidRecorder.stopPlayback();
            }
        });

        var miniSeek = $("miniSeek");
        miniSeek.addEventListener("mousedown", function () { seekingActive = true; });
        miniSeek.addEventListener("touchstart", function () { seekingActive = true; });
        miniSeek.addEventListener("input", function () {
            var dur = Number(appData.state.playDurationMs || 0);
            var pos = Math.round((Number(this.value) / 1000) * dur);
            $("miniTime").textContent = formatClock(pos, false) + " / " + formatClock(dur, false);
        });
        miniSeek.addEventListener("change", function () {
            seekingActive = false;
            var dur = Number(appData.state.playDurationMs || 0);
            var pos = Math.round((Number(this.value) / 1000) * dur);
            if (window.AndroidRecorder && window.AndroidRecorder.seekPlayback) {
                window.AndroidRecorder.seekPlayback(pos);
            }
        });

        // Recordings filter & search
        var chips = document.querySelectorAll(".filter-chip");
        for (var f = 0; f < chips.length; f++) {
            chips[f].addEventListener("click", function () {
                activeFilter = this.getAttribute("data-filter");
                for (var x = 0; x < chips.length; x++) {
                    chips[x].className = chips[x] === this ? "filter-chip active" : "filter-chip";
                }
                renderRecordingsList();
            });
        }
        $("searchClips").addEventListener("input", function () {
            searchQuery = this.value || "";
            $("btnClearSearch").style.display = searchQuery ? "inline-block" : "none";
            renderRecordingsList();
        });
        $("btnClearSearch").addEventListener("click", function () {
            searchQuery = "";
            $("searchClips").value = "";
            this.style.display = "none";
            renderRecordingsList();
        });

        // Import buttons
        var triggerImport = function () {
            if (window.AndroidRecorder && window.AndroidRecorder.importAudio) {
                window.AndroidRecorder.importAudio();
            }
        };
        $("btnListImport").addEventListener("click", triggerImport);
        $("btnStudioImport").addEventListener("click", triggerImport);
        $("btnBottomImport").addEventListener("click", triggerImport);

        // Studio settings
        var cfgIds = ["cfgFormat", "cfgSampleRate", "cfgBitrate", "cfgChannels", "cfgSource", "cfgKeepScreen", "cfgAutoExport"];
        for (var c = 0; c < cfgIds.length; c++) {
            $(cfgIds[c]).addEventListener("change", pushStudioSettings);
        }
        $("btnStudioExportAll").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.exportAllRecordings) {
                window.AndroidRecorder.exportAllRecordings();
            }
        });

        // Detail modal actions
        $("btnDetailSaveTitle").addEventListener("click", function () {
            var nextTitle = ($("detailTitleInput").value || "").trim();
            if (!nextTitle) {
                showToast("Enter a title");
                return;
            }
            if (window.AndroidRecorder && window.AndroidRecorder.renameRecording) {
                if (window.AndroidRecorder.renameRecording(activeDetailId, nextTitle)) {
                    showToast("Renamed");
                    loadSnapshot();
                }
            }
        });

        $("btnDetailStar").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.toggleStar) {
                var starred = window.AndroidRecorder.toggleStar(activeDetailId);
                this.className = "btn-star-modal" + (starred ? " starred" : "");
                loadSnapshot();
            }
        });

        $("btnDetailAddMark").addEventListener("click", function () {
            var st = appData.state || {};
            if (st.playId !== activeDetailId || st.playState === "IDLE") return;
            if (window.AndroidRecorder && window.AndroidRecorder.addBookmark) {
                var res = window.AndroidRecorder.addBookmark(activeDetailId, Number(st.playPositionMs || 0), "");
                if (res) {
                    try {
                        renderDetailBookmarks(JSON.parse(res));
                        loadSnapshot();
                        showToast("Bookmark added");
                    } catch (ignored) {}
                }
            }
        });

        $("trimStartInput").addEventListener("input", updateTrimLabel);
        $("trimEndInput").addEventListener("input", updateTrimLabel);

        var runTrim = function (replaceOriginal) {
            var s = Math.max(0, parseInt($("trimStartInput").value, 10) || 0);
            var e = Math.max(0, parseInt($("trimEndInput").value, 10) || 0);
            if (e <= s) {
                showToast("End time must be after Start time");
                return;
            }
            if (window.AndroidRecorder && window.AndroidRecorder.trimRecording) {
                var res = window.AndroidRecorder.trimRecording(activeDetailId, s * 1000, e * 1000, replaceOriginal);
                if (res) {
                    showToast(replaceOriginal ? "Recording trimmed" : "Trimmed copy saved");
                    closeModal("detailModal");
                    loadSnapshot();
                } else {
                    showToast("Could not trim this audio format");
                }
            }
        };
        $("btnTrimCopy").addEventListener("click", function () { runTrim(false); });
        $("btnTrimReplace").addEventListener("click", function () {
            openConfirm("Trim & Replace", "Replace the original recording with the trimmed range?", function () {
                runTrim(true);
            });
        });

        $("btnDetailShare").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.shareRecording) {
                window.AndroidRecorder.shareRecording(activeDetailId);
            }
        });
        $("btnDetailExport").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.exportRecording) {
                window.AndroidRecorder.exportRecording(activeDetailId);
            }
        });
        $("btnDetailDelete").addEventListener("click", function () {
            openConfirm("Delete Recording", "Permanently delete this recording from device?", function () {
                if (window.AndroidRecorder && window.AndroidRecorder.deleteRecording) {
                    if (window.AndroidRecorder.deleteRecording(activeDetailId)) {
                        closeModal("detailModal");
                        showToast("Recording deleted");
                        loadSnapshot();
                    }
                }
            });
        });

        $("btnConfirmOk").addEventListener("click", function () {
            closeModal("confirmModal");
            if (typeof confirmAction === "function") {
                var fn = confirmAction;
                confirmAction = null;
                fn();
            }
        });

        // Theme modal (Default + HEX only)
        $("btnTheme").addEventListener("click", function () {
            $("themeError").textContent = "";
            openModal("themeModal");
        });
        $("themeHex").addEventListener("input", function () {
            var v = validHex(this.value);
            if (v) {
                $("themePreview").style.backgroundColor = v;
                $("themeError").textContent = "";
            }
        });
        $("btnThemeReset").addEventListener("click", function () {
            applyTheme(DEFAULT_THEME, true);
            $("themeError").textContent = "";
            showToast("Default theme restored");
        });
        $("btnThemeApply").addEventListener("click", function () {
            if (!applyTheme($("themeHex").value, true)) {
                $("themeError").textContent = "Enter a valid 6-digit HEX code, e.g. #A855F7";
                return;
            }
            closeModal("themeModal");
            showToast("Theme updated");
        });

        // About & Support Us
        $("btnAbout").addEventListener("click", function () {
            updateSupportAddress();
            openModal("aboutModal");
        });
        $("selectCryptoCoin").addEventListener("change", updateSupportAddress);
        $("btnCopyCryptoAddress").addEventListener("click", function () {
            var addr = $("cryptoAddressDisplay").textContent || "";
            if (window.AndroidRecorder && window.AndroidRecorder.copyText) {
                window.AndroidRecorder.copyText(addr);
            }
            $("copyCryptoLabel").textContent = "Copied!";
            showToast("Address copied");
            window.setTimeout(function () {
                $("copyCryptoLabel").textContent = "Copy Address";
            }, 1500);
        });
        $("btnVisitRepo").addEventListener("click", function () {
            if (window.AndroidRecorder && window.AndroidRecorder.openRepository) {
                window.AndroidRecorder.openRepository();
            }
        });

        window.addEventListener("resize", drawWaveform);
    }

    window.nativeReady = function (nativeTheme, initialState) {
        var savedTheme = nativeTheme || DEFAULT_THEME;
        try {
            if (!nativeTheme) savedTheme = localStorage.getItem(STORAGE_THEME) || DEFAULT_THEME;
        } catch (ignored) {}
        applyTheme(savedTheme, false);
        if (initialState && initialState.recState) {
            appData.state = initialState;
        }
        loadSnapshot();
    };

    document.addEventListener("DOMContentLoaded", function () {
        bindEvents();
        updateSupportAddress();
        var fallbackTheme = DEFAULT_THEME;
        try {
            fallbackTheme = localStorage.getItem(STORAGE_THEME) || DEFAULT_THEME;
        } catch (ignored) {}
        applyTheme(fallbackTheme, false);
        loadSnapshot();
        window.setTimeout(drawWaveform, 60);
    });
})();
