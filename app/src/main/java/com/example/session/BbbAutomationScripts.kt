package com.example.session

import org.json.JSONObject

/**
 * JavaScript helpers injected strictly into verified HTTPS BigBlueButton pages.
 * Safety invariants:
 * - Microphone, camera, and screen capture stay strictly OFF via OS/WebView enforcement:
 *   1) AndroidManifest.xml declares NO RECORD_AUDIO and NO CAMERA permissions.
 *   2) WebChromeClient.onPermissionRequest strictly denies RESOURCE_AUDIO_CAPTURE / RESOURCE_VIDEO_CAPTURE.
 *   3) We intentionally do NOT mutate navigator.mediaDevices.getUserMedia (read-only patching breaks
 *      BigBlueButton's own webrtc-adapter startup bundle with TypeError).
 * - Never clicks Microphone, Webcam, Screen Share, Echo Test, or Leave Audio controls.
 * - Only taps "Listen only" / "تنها شنونده" or "Join audio" / "پیوستن به صوت جلسه" when enabled.
 * - Opens the mobile Public Chat side panel automatically before sending greeting or quick comments.
 */
object BbbAutomationScripts {

    /**
     * Inspects live BBB DOM to verify actual room entry, slides/users visibility,
     * audio connection state (listen-only vs modal vs disconnected), chat panel state,
     * and honest DOM diagnostics when html5client is still booting or stalled.
     */
    val INSPECT_BBB_ROOM_JS: String = """
        (function() {
          function norm(s) {
            return (s || '')
              .replace(/[يىے]/g, 'ی')
              .replace(/ك/g, 'ک')
              .replace(/ة/g, 'ه')
              .replace(/[\u00ad\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, '')
              .replace(/[\u00a0\u200b\u200c]/g, ' ')
              .replace(/\s+/g, ' ')
              .trim()
              .toLowerCase();
          }
          function isVis(el) {
            if (!el) return false;
            var r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
          }
          function btnLabel(el) {
            return norm((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('data-test') || '') + ' ' + (el.getAttribute('title') || ''));
          }
          function extractNonChatText(root) {
            if (!root) return '';
            try {
              var clone = root.cloneNode(true);
              var excluded = clone.querySelectorAll('[data-test="chatMessages"], [data-test="publicChat"], script, style, noscript');
              for (var ex = 0; ex < excluded.length; ex++) {
                if (excluded[ex].parentNode) excluded[ex].parentNode.removeChild(excluded[ex]);
              }
              return (clone.textContent || '').trim();
            } catch (e) {
              return '';
            }
          }
          var bodyEl = document.body;
          var bodyText = (bodyEl ? (bodyEl.innerText || '') : '').trim();
          var nonChatText = extractNonChatText(bodyEl);
          var nonChatNorm = norm(nonChatText);
          var appRoot = document.querySelector('#app, #root, main#app');
          var hasAppRoot = !!appRoot;
          var childCount = appRoot ? appRoot.children.length : (bodyEl ? bodyEl.children.length : 0);
          var hasBbbLoading = !!document.querySelector('[class*="spinner" i], [class*="loading" i], [data-test="loadingScreen"], [aria-busy="true"]');
          var pageTitle = (document.title || '').slice(0, 60);
          var visibleSnippet = bodyText.replace(/\s+/g, ' ').slice(0, 140);
          var readyState = document.readyState || '';

          var hasSlides = !!document.querySelector('[data-test="presentationContainer"], [data-test="whiteboard"], .tl-container, svg.presentation, [id*="whiteboard"], [class*="presentation"], canvas');
          var hasUsersList = !!document.querySelector('[data-test="userList"], [data-test="userListToggleButton"], [data-test="toggleUserListButton"], [data-test="userListContent"]');
          var chatInput = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
          var chatInputVisible = isVis(chatInput);

          var audioModal = document.querySelector('[data-test="audioModal"], [role="dialog"]');
          var modalOpen = false;
          var audioConnectedListenOnly = false;
          var audioDisconnected = false;
          var chatToggleAvailable = false;
          var usersToggleAvailable = false;

          var buttons = Array.from(document.querySelectorAll('button, [role="button"]'));
          for (var i = 0; i < buttons.length; i++) {
            var b = buttons[i];
            if (!isVis(b)) continue;
            var lbl = btnLabel(b);
            if (!lbl) continue;
            if (lbl.includes('listen only') || lbl.includes('listenonly') || lbl.includes('تنها شنونده') || lbl.includes('فقط شنونده')) {
              if (audioModal && audioModal.contains(b)) {
                modalOpen = true;
              } else {
                modalOpen = true;
              }
            }
            if (lbl.includes('leave audio') || lbl.includes('leaveaudio') || lbl.includes('خروج از صوت') || lbl.includes('قطع صوت')) {
              audioConnectedListenOnly = true;
            }
            if (lbl.includes('join audio') || lbl.includes('joinaudio') || lbl.includes('پیوستن به صوت جلسه') || lbl.includes('پیوستن به صوت') || lbl.includes('اتصال صوتی')) {
              audioDisconnected = true;
            }
            if (lbl.includes('public chat') || lbl.includes('chatbutton') || lbl.includes('چت عمومی') || lbl.includes('گفتگوی عمومی') || (lbl.includes('چت') && !lbl.includes('بستن'))) {
              chatToggleAvailable = true;
            }
            if (lbl.includes('userlisttoggle') || lbl.includes('toggleuserlist') || lbl.includes('toggle user list') || lbl.includes('users') || lbl.includes('کاربران') || lbl.includes('فهرست کاربران')) {
              usersToggleAvailable = true;
            }
          }

          // Fallback check: BBB renders data-test="listenOnly" icon or status badge outside modal
          if (!audioConnectedListenOnly && !modalOpen && !audioDisconnected) {
            var loBadge = document.querySelector('[data-test="listenOnlyBtn"], [data-test="leaveAudio"]');
            if (loBadge && isVis(loBadge)) audioConnectedListenOnly = true;
          }

          var audioState = 'unknown';
          if (audioConnectedListenOnly) audioState = 'connected_listen_only';
          else if (modalOpen) audioState = 'modal_open';
          else if (audioDisconnected) audioState = 'disconnected';

          var isWaitingForClass = (nonChatNorm.includes('هنوز بیش از') && (nonChatNorm.includes('تا شروع') || nonChatNorm.includes('باقی مانده'))) ||
                                  nonChatNorm.includes('تا شروع برگزاری باقی مانده') ||
                                  nonChatNorm.includes('در شروع زمان برگزاری وارد جلسه شوید') ||
                                  nonChatNorm.includes('جلسه هنوز شروع نشده') ||
                                  nonChatNorm.includes('زمان شروع جلسه فرا نرسیده') ||
                                  nonChatNorm.includes('منتظر شروع جلسه') ||
                                  nonChatNorm.includes('هنوز جلسه فعال نشده') ||
                                  nonChatNorm.includes('جلسه هنوز فعال نشده') ||
                                  nonChatNorm.includes('تخمین زمان انتظار') ||
                                  nonChatNorm.includes('در انتظار شروع') ||
                                  nonChatNorm.includes('در انتظار فعال شدن') ||
                                  nonChatNorm.includes('در انتظار ورود استاد') ||
                                  nonChatNorm.includes('منتظر فعال شدن') ||
                                  nonChatNorm.includes('منتظر ورود استاد') ||
                                  nonChatNorm.includes('منتظر تایید') ||
                                  nonChatNorm.includes('هنوز باز نشده') ||
                                  nonChatNorm.includes('waiting for the meeting to start') ||
                                  nonChatNorm.includes('waiting for moderator') ||
                                  nonChatNorm.includes('waiting for a moderator') ||
                                  nonChatNorm.includes('guest lobby') ||
                                  nonChatNorm.includes('session is not active') ||
                                  nonChatNorm.includes('has not started yet');

          var hasMeetingEndedText = !isWaitingForClass && (
                                    nonChatNorm.includes('جلسه پایان یافته') ||
                                    nonChatNorm.includes('جلسه به پایان رسید') ||
                                    nonChatNorm.includes('کلاس پایان یافته') ||
                                    nonChatNorm.includes('کلاس به پایان رسید') ||
                                    nonChatNorm.includes('اتاق بسته شد') ||
                                    nonChatNorm.includes('meeting has ended') ||
                                    nonChatNorm.includes('this meeting has ended') ||
                                    nonChatNorm.includes('session has ended') ||
                                    nonChatNorm.includes('the meeting was ended'));

          var hasErrorText = !isWaitingForClass && (
                             nonChatNorm.includes('صفحه مورد نظر یافت نشد') ||
                             hasMeetingEndedText ||
                             nonChatNorm.includes('failed to join') ||
                             nonChatNorm.includes('unable to connect') ||
                             nonChatNorm.includes('could not connect') ||
                             nonChatNorm.includes('invalid session') ||
                             nonChatNorm.includes('session token') ||
                             nonChatNorm.includes('توکن نامعتبر') ||
                             nonChatNorm.includes('نشست نامعتبر') ||
                             nonChatNorm.includes('browser not supported') ||
                             nonChatNorm.includes('update your browser') ||
                             nonChatNorm.includes('مرورگر پشتیبانی') ||
                             nonChatNorm.includes('404 not found') ||
                             nonChatNorm.includes('error 404'));
          var errorSnippet = hasErrorText ? visibleSnippet : '';
          var hasMeetingShell = !!document.querySelector('[data-test="actionsBar"], [data-test="presentationTitle"], [data-test="audioModal"], [data-test="chatButton"], [data-test="navbar"]');
          var inMeeting = !isWaitingForClass && !hasErrorText && (hasSlides || hasUsersList || chatInputVisible || chatToggleAvailable || usersToggleAvailable || audioState !== 'unknown' || hasMeetingShell);

          return JSON.stringify({
            inMeeting: inMeeting,
            hasSlides: hasSlides,
            hasUsersList: hasUsersList,
            audioState: audioState,
            chatInputVisible: chatInputVisible,
            chatToggleAvailable: chatToggleAvailable,
            usersToggleAvailable: usersToggleAvailable,
            bodyTextLen: bodyText.length,
            hasErrorText: hasErrorText,
            errorSnippet: errorSnippet,
            readyState: readyState,
            childCount: childCount,
            hasAppRoot: hasAppRoot,
            hasBbbLoading: hasBbbLoading,
            pageTitle: pageTitle,
            visibleSnippet: visibleSnippet,
            isWaitingForClass: isWaitingForClass,
            hasMeetingEndedText: hasMeetingEndedText
          });
        })();
    """.trimIndent()

    /**
     * Strictly finds and clicks BigBlueButton's ReactModal «جزئیات جلسه» close button
     * using ONLY the exact selector: button[aria-label="بستن جزئیات جلسه"].
     * Never searches generic close buttons or generic "بستن" text, and never touches
     * the Public Chat panel, Audio Modal, or Users list drawer.
     */
    val DISMISS_SESSION_DETAILS_MODAL_JS: String = """
        (function() {
          function isVisible(el) {
            if (!el || el.disabled) return false;
            var r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
          }
          function isProtectedDialog(dialog) {
            if (!dialog) return false;
            var dt = (dialog.getAttribute('data-test') || '').toLowerCase();
            if (dt === 'audiomodal' || dt === 'userlist' || dt === 'userlistcontent' || dt === 'publicchat' || dt === 'chat') return true;
            if (dialog.querySelector('#message-input, [data-test="messageInput"], [data-test="audioModal"], [data-test="userListContent"]')) return true;
            return false;
          }
          var selector = 'button[aria-label="بستن جزئیات جلسه"]';
          var buttons = document.querySelectorAll(selector);
          for (var i = 0; i < buttons.length; i++) {
            var btn = buttons[i];
            if (!isVisible(btn)) continue;
            var dialog = btn.closest('[role="dialog"]');
            if (isProtectedDialog(dialog)) continue;
            btn.click();
            return 'clicked';
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Verifies whether the «جزئیات جلسه» ReactModal is still open by checking strictly
     * for a visible button[aria-label="بستن جزئیات جلسه"] inside the DOM.
     */
    val IS_SESSION_DETAILS_MODAL_OPEN_JS: String = """
        (function() {
          var buttons = document.querySelectorAll('button[aria-label="بستن جزئیات جلسه"]');
          for (var i = 0; i < buttons.length; i++) {
            var btn = buttons[i];
            var r = btn.getBoundingClientRect();
            if (r.width > 0 && r.height > 0) return 'open';
          }
          return 'closed';
        })();
    """.trimIndent()

    /**
     * Attempts to click the "Listen only" / "تنها شنونده" / "فقط شنونده" option,
     * or the bottom speaker "Join audio" / "پیوستن به صوت جلسه" button if disconnected.
     * Explicitly refuses microphone, webcam, screen share, echo test, and leave-audio buttons.
     */
    val TRY_JOIN_LISTEN_ONLY_JS: String = """
        (function() {
          function norm(s) { return (s || '').replace(/\u200c/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
          function isVisible(el) {
            if (!el || el.disabled) return false;
            var rect = el.getBoundingClientRect();
            return rect.width > 0 && rect.height > 0;
          }
          function forbidden(t) {
            return t.includes('microphone') || t.includes('میکروفون') ||
                   t.includes('webcam') || t.includes('وبکم') || t.includes('وب کم') ||
                   t.includes('camera') || t.includes('دوربین') ||
                   t.includes('share screen') || t.includes('اشتراک صفحه') ||
                   t.includes('echo test') || t.includes('تست اکو') || t.includes('تست صدا') ||
                   t.includes('leave audio') || t.includes('leaveaudio') || t.includes('خروج از صوت') || t.includes('قطع صوت') ||
                   t.includes('raise hand') || t.includes('بلند کردن دست') ||
                   t.includes('reaction') || t.includes('واکنش');
          }
          var buttons = Array.from(document.querySelectorAll('button, [role="button"], a'));
          // If already connected (leave audio control visible), never click anything
          for (var k = 0; k < buttons.length; k++) {
            var bk = buttons[k];
            if (!isVisible(bk)) continue;
            var lk = norm((bk.innerText || '') + ' ' + (bk.getAttribute('aria-label') || '') + ' ' + (bk.getAttribute('data-test') || ''));
            if (lk.includes('leave audio') || lk.includes('leaveaudio') || lk.includes('خروج از صوت') || lk.includes('قطع صوت')) {
              return 'already_connected';
            }
          }
          // Priority 1: Explicit listen-only option inside audio modal (no echo test)
          for (var i = 0; i < buttons.length; i++) {
            var b = buttons[i];
            if (!isVisible(b)) continue;
            var label = norm((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-test') || ''));
            if (!label || forbidden(label)) continue;
            if (label.includes('listen only') || label.includes('listenonly') || label.includes('تنها شنونده') || label.includes('فقط شنونده') || label.includes('شنونده')) {
              b.click();
              return 'clicked_listen_only';
            }
          }
          // Priority 2: Bottom speaker "پیوستن به صوت جلسه" / "Join audio" button if audio is not yet connected
          for (var j = 0; j < buttons.length; j++) {
            var bj = buttons[j];
            if (!isVisible(bj)) continue;
            var lj = norm((bj.innerText || '') + ' ' + (bj.getAttribute('aria-label') || '') + ' ' + (bj.getAttribute('data-test') || ''));
            if (!lj || forbidden(lj)) continue;
            if (lj.includes('join audio') || lj.includes('joinaudio') || lj.includes('پیوستن به صوت جلسه') || lj.includes('پیوستن به صوت') || lj.includes('اتصال صوتی')) {
              bj.click();
              return 'clicked_join_audio';
            }
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Shared read-only JS helper that refreshes moderator/presenter and current-user caches
     * from BigBlueButton's user list DOM without clicking or modifying any control.
     */
    private val REFRESH_USER_CACHE_JS_FN: String = """
          function normText(s) {
            return (s || '')
              .replace(/[يىے]/g, 'ی')
              .replace(/ك/g, 'ک')
              .replace(/ة/g, 'ه')
              .replace(/[\u00ad\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, '')
              .replace(/[\u00a0\u200b\u200c]/g, ' ')
              .replace(/\s+/g, ' ')
              .trim()
              .toLowerCase();
          }
          function stripRoleSuffix(name) {
            return (name || '')
              .replace(/\s*\((?:you|شما|moderator|presenter|مدیر|ناظر|ارائه‌دهنده|ارائه دهنده|استاد)\)\s*$/ig, '')
              .replace(/\s+/g, ' ')
              .trim();
          }
          function refreshUserCache() {
            var cache = window.__uiLmsModeratorCache || { names: {}, ids: {} };
            if (!cache.names) cache.names = {};
            if (!cache.ids) cache.ids = {};
            var idByName = window.__uiLmsUserIdByName || {};
            var userItems = document.querySelectorAll('[data-test="userListItem"], [data-test="userListItemCurrent"], [data-test^="userListItem"]');
            for (var u = 0; u < userItems.length; u++) {
              var item = userItems[u];
              var dt = (item.getAttribute('data-test') || '').toLowerCase();
              var uid = (item.getAttribute('data-user-id') || item.getAttribute('data-userid') || '').trim();
              var nameEl = item.querySelector('[data-test="userListItemName"], [class*="userName" i], span[aria-label], [class*="name" i]');
              var rawName = nameEl ? (nameEl.innerText || nameEl.textContent || '') : (item.innerText || item.textContent || '');
              var cleanName = stripRoleSuffix(rawName.split('\n')[0] || rawName);
              var nName = normText(cleanName);
              if (nName && uid) idByName[nName] = uid;
              var rawItemNorm = normText((item.innerText || '') + ' ' + (item.getAttribute('aria-label') || '') + ' ' + dt);
              var isCurrent = (dt === 'userlistitemcurrent') || item.matches('[data-test="userListItemCurrent"]') || /\(\s*(?:you|شما)\s*\)/i.test(rawName);
              if (isCurrent) {
                if (nName) window.__uiLmsCurrentUserName = nName;
                if (uid) window.__uiLmsCurrentUserId = uid;
              }
              var roleAttr = (item.getAttribute('data-role') || '').toUpperCase();
              var hasModBadge = roleAttr === 'MODERATOR' ||
                                dt.includes('moderator') ||
                                dt.includes('presenter') ||
                                !!item.querySelector('[data-test*="moderator" i], [data-test*="presenter" i], [data-icon="presenter"], [class*="moderator" i], [class*="presenter" i], [aria-label*="moderator" i], [aria-label*="presenter" i], [aria-label*="مدیر"], [aria-label*="ناظر"], [aria-label*="ارائه"], [aria-label*="استاد"], [title*="moderator" i], [title*="presenter" i], [title*="مدیر"], [title*="ارائه"]') ||
                                /\(\s*(?:moderator|presenter|مدیر|ناظر|ارائه‌دهنده|ارائه دهنده|استاد)\s*\)/i.test(rawItemNorm);
              if (hasModBadge) {
                if (nName) cache.names[nName] = true;
                if (uid) cache.ids[uid] = true;
              }
            }
            window.__uiLmsModeratorCache = cache;
            window.__uiLmsUserIdByName = idByName;
            return cache;
          }
    """.trimIndent()

    /**
     * Opens the mobile BBB Public Chat side panel step by step:
     * 1. Returns 'already_open' if the public chat input is already visible.
     * 2. Clicks Public Chat button if visible ('clicked_public_chat').
     * 3. Otherwise clicks mobile Users / sidebar toggle button ('clicked_users_drawer').
     * Dispatches resize, scrolls public chat to bottom, and refreshes moderator/current-user caches.
     * Explicitly refuses microphone, webcam, screen share, echo test, and leave-audio buttons.
     */
    val OPEN_CHAT_PANEL_JS: String = """
        (function() {
          $REFRESH_USER_CACHE_JS_FN
          function norm(s) { return normText(s); }
          function isVisible(el) {
            if (!el || el.disabled) return false;
            var rect = el.getBoundingClientRect();
            return rect.width > 0 && rect.height > 0;
          }
          function isPrivateChat(el) {
            if (!el || !el.closest) return false;
            return !!el.closest('[data-test*="privateChat" i], [data-test*="private-chat" i], [data-chat-type="private" i], [id*="privateChat" i]');
          }
          function scrollPublicChatToBottom() {
            var containers = document.querySelectorAll('[data-test="chatMessages"], [data-test="publicChat"]');
            for (var c = 0; c < containers.length; c++) {
              if (!isPrivateChat(containers[c])) {
                containers[c].scrollTop = containers[c].scrollHeight;
              }
            }
          }
          function afterOpenNotify() {
            try { window.dispatchEvent(new Event('resize')); } catch (e) {}
            scrollPublicChatToBottom();
            refreshUserCache();
            setTimeout(function() {
              try { window.dispatchEvent(new Event('resize')); } catch (e) {}
              scrollPublicChatToBottom();
              refreshUserCache();
            }, 150);
          }
          function forbidden(t) {
            return t.includes('microphone') || t.includes('میکروفون') ||
                   t.includes('webcam') || t.includes('وبکم') || t.includes('وب کم') ||
                   t.includes('camera') || t.includes('دوربین') ||
                   t.includes('share screen') || t.includes('اشتراک صفحه') ||
                   t.includes('echo test') || t.includes('تست اکو') ||
                   t.includes('leave audio') || t.includes('خروج از صوت') ||
                   t.includes('logout') || t.includes('خروج');
          }
          refreshUserCache();
          var input = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
          if (isVisible(input)) {
            afterOpenNotify();
            return 'already_open';
          }

          // Step 1: Prefer explicit Public Chat button (works on desktop and once mobile drawer is open)
          var chatBtnSelectors = [
            '[data-test="chatButton"]',
            '[data-test="publicChat"]',
            'button[aria-label*="Public Chat" i]',
            'button[aria-label*="چت عمومی"]',
            'button[aria-label*="گفتگوی عمومی"]'
          ];
          for (var s = 0; s < chatBtnSelectors.length; s++) {
            var el = document.querySelector(chatBtnSelectors[s]);
            if (isVisible(el)) {
              el.click();
              afterOpenNotify();
              return 'clicked_public_chat';
            }
          }
          var buttons = Array.from(document.querySelectorAll('button, [role="button"], div[tabindex="0"], a'));
          for (var i = 0; i < buttons.length; i++) {
            var b = buttons[i];
            if (!isVisible(b)) continue;
            var lbl = norm((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-test') || ''));
            if (!lbl || forbidden(lbl) || lbl.includes('بستن') || lbl.includes('close')) continue;
            if (lbl.includes('public chat') || lbl.includes('چت عمومی') || lbl.includes('گفتگوی عمومی') || lbl === 'چت' || lbl === 'گفتگو') {
              b.click();
              afterOpenNotify();
              return 'clicked_public_chat';
            }
          }

          // Step 2: On mobile BBB widths, open the Users / Sidebar drawer so Public Chat button appears
          var drawerSelectors = [
            '[data-test="userListToggleButton"]',
            '[data-test="toggleUserListButton"]',
            'button[aria-label*="Toggle User List" i]',
            'button[aria-label*="Users" i]',
            'button[aria-label*="کاربران"]',
            'button[aria-label*="فهرست کاربران"]'
          ];
          for (var d = 0; d < drawerSelectors.length; d++) {
            var dr = document.querySelector(drawerSelectors[d]);
            if (isVisible(dr)) {
              dr.click();
              afterOpenNotify();
              return 'clicked_users_drawer';
            }
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Checks whether the BBB meeting UI appears loaded and ready for public chat.
     */
    val CHECK_CHAT_READY_JS: String = """
        (function() {
          var input = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
          if (!input) return 'waiting';
          var r = input.getBoundingClientRect();
          return (r.width > 0 && r.height > 0) ? 'ready' : 'waiting';
        })();
    """.trimIndent()

    /**
     * Builds a safe MutationObserver script watching ONLY the public chat container.
     * - Escapes [currentUserName] via JSONObject.quote to prevent script injection.
     * - Single-level msgListItem / chatMessage selection with separate text, sender, and timestamp extraction.
     * - Ignores private chat containers and system/welcome rows (no fake default participant name).
     * - Tracks processed nodes in a WeakSet and computes stable fingerprints without DOM indices.
     * - Marks initial-scan and post-remount messages as isPreJoin.
     * - Debounces observer callbacks at 200ms and scopes message observation strictly to the chat container.
     * - Emits to window.AndroidBbbBridge.onChatMessageV2 with fallback to onChatMessage.
     */
    fun buildInstallChatObserverJs(currentUserName: String): String {
        val quotedUser = JSONObject.quote(currentUserName.trim())
        return """
            (function() {
              var configuredCurrentUser = $quotedUser;
              $REFRESH_USER_CACHE_JS_FN
              var normConfiguredUser = normText(stripRoleSuffix(configuredCurrentUser));
              if (normConfiguredUser) {
                window.__uiLmsCurrentUserName = window.__uiLmsCurrentUserName || normConfiguredUser;
              }
              if (window.__uiLmsChatObserverInstalled) return 'already';
              window.__uiLmsChatObserverInstalled = true;

              var DEBOUNCE_MS = 200;
              var processedNodes = new WeakSet();
              var seenFingerprints = new Set();
              var currentContainer = null;
              var containerObserver = null;
              var mountObserver = null;
              var scanTimer = null;
              var mountTimer = null;
              var lastSender = '';
              var lastSenderId = null;
              var lastSenderIsSelf = false;
              var lastSenderIsInstructor = false;

              function hashStr(str) {
                var h = 2166136261;
                for (var p = 0; p < str.length; p++) {
                  h ^= str.charCodeAt(p);
                  h = Math.imul(h, 16777619);
                }
                return (h >>> 0).toString(16);
              }

              function isPrivateChatContainer(el) {
                if (!el) return false;
                if (el.closest && el.closest('[data-test*="privateChat" i], [data-test*="private-chat" i], [data-chat-type="private" i], [id*="privateChat" i]')) {
                  return true;
                }
                var aria = normText((el.getAttribute && el.getAttribute('aria-label')) || '');
                if (aria && (aria.includes('private chat') || aria.includes('چت خصوصی') || aria.includes('گفتگوی خصوصی'))) {
                  return true;
                }
                return false;
              }

              function findPublicChatContainer() {
                var candidates = document.querySelectorAll('[data-test="chatMessages"], [data-test="publicChat"]');
                for (var c = 0; c < candidates.length; c++) {
                  var cand = candidates[c];
                  if (!isPrivateChatContainer(cand)) return cand;
                }
                return null;
              }

              function isSystemMessageRow(node) {
                if (!node) return true;
                var dt = (node.getAttribute('data-test') || '').toLowerCase();
                if (dt.includes('system') || dt === 'chatwelcomemessage') return true;
                var cls = (node.className && typeof node.className === 'string') ? node.className.toLowerCase() : '';
                if (cls.includes('systemmessage') || cls.includes('welcome')) return true;
                if (node.querySelector && node.querySelector('[data-test="systemMessage"], [data-test="chatWelcomeMessage"], [class*="systemMessage" i]')) {
                  return true;
                }
                return false;
              }

              function extractMessageText(node) {
                var textEl = node.querySelector('[data-test="chatUserMessageText"], [data-test="messageText"], [class*="messageText" i]');
                if (textEl) {
                  return (textEl.innerText || textEl.textContent || '').trim();
                }
                try {
                  var clone = node.cloneNode(true);
                  var meta = clone.querySelectorAll('[data-test="chatUserMessageName"], [data-test="msgName"], [class*="userName" i], [class*="senderName" i], time, [data-test="chatUserMessageTime"], [data-test="msgTime"], [class*="time" i], header');
                  for (var m = 0; m < meta.length; m++) {
                    if (meta[m].parentNode) meta[m].parentNode.removeChild(meta[m]);
                  }
                  return (clone.textContent || '').trim();
                } catch (e) {
                  return '';
                }
              }

              function extractSenderRaw(node) {
                var senderEl = node.querySelector('[data-test="chatUserMessageName"], [data-test="msgName"], [class*="userName" i], [class*="senderName" i], header strong');
                if (!senderEl) return '';
                return (senderEl.innerText || senderEl.textContent || '').trim();
              }

              function extractTimestamp(node) {
                var timeEl = node.querySelector('time, [data-test="chatUserMessageTime"], [data-test="msgTime"], [class*="time" i]');
                if (!timeEl) return '';
                return ((timeEl.getAttribute && timeEl.getAttribute('datetime')) || timeEl.innerText || timeEl.textContent || '').trim();
              }

              function resolveSenderId(node, normSender) {
                var attrId = (node.getAttribute('data-user-id') || node.getAttribute('data-userid') || node.getAttribute('data-sender-id') || '').trim();
                if (attrId) return attrId;
                var senderNode = node.querySelector('[data-user-id], [data-userid], [data-sender-id]');
                if (senderNode) {
                  var innerId = (senderNode.getAttribute('data-user-id') || senderNode.getAttribute('data-userid') || senderNode.getAttribute('data-sender-id') || '').trim();
                  if (innerId) return innerId;
                }
                var idByName = window.__uiLmsUserIdByName || {};
                if (normSender && idByName[normSender]) return idByName[normSender];
                if (normSender) return 'name:' + hashStr(normSender);
                return null;
              }

              function computeStableFingerprint(node, normSender, timestamp, text) {
                var explicitId = (node.getAttribute('data-msg-id') || node.getAttribute('data-message-id') || node.getAttribute('data-test-id') || node.getAttribute('id') || '').trim();
                if (explicitId) return 'id:' + explicitId;
                var msgTextEl = node.querySelector('[data-msg-id], [data-message-id]');
                if (msgTextEl) {
                  var innerMsgId = (msgTextEl.getAttribute('data-msg-id') || msgTextEl.getAttribute('data-message-id') || '').trim();
                  if (innerMsgId) return 'id:' + innerMsgId;
                }
                var key = (normSender || '') + '|' + normText(timestamp) + '|' + normText(text).slice(0, 120);
                return 'fp:' + hashStr(key);
              }

              function emitMessage(payloadObj) {
                var bridge = window.AndroidBbbBridge;
                if (!bridge) return;
                if (bridge.onChatMessageV2) {
                  bridge.onChatMessageV2(JSON.stringify(payloadObj));
                } else if (bridge.onChatMessage) {
                  bridge.onChatMessage(payloadObj.id, payloadObj.sender, payloadObj.text);
                }
              }

              function scanContainer(container, isPreJoin) {
                if (!container || isPrivateChatContainer(container)) return;
                var modCache = refreshUserCache();
                var activeCurrentUser = normText(stripRoleSuffix(window.__uiLmsCurrentUserName || normConfiguredUser || ''));
                var activeCurrentUserId = window.__uiLmsCurrentUserId || '';
                var rows = container.querySelectorAll('[data-test="msgListItem"], [data-test="chatMessage"]');
                for (var r = 0; r < rows.length; r++) {
                  var node = rows[r];
                  if (processedNodes.has(node)) continue;
                  if (isPrivateChatContainer(node)) continue;
                  // Single-level selection: skip wrapper rows that contain another matching message element
                  if (node.querySelector('[data-test="msgListItem"], [data-test="chatMessage"]')) continue;
                  if (isSystemMessageRow(node)) {
                    processedNodes.add(node);
                    continue;
                  }

                  var text = extractMessageText(node);
                  if (!text || text.length > 500) {
                    processedNodes.add(node);
                    continue;
                  }
                  var timestamp = extractTimestamp(node);
                  var rawSenderLabel = extractSenderRaw(node);
                  var groupNode = (node.parentElement && node.parentElement.closest) ? node.parentElement.closest('[data-test="msgListItem"]') : null;
                  var validGroupNode = (groupNode && container.contains(groupNode) && !isPrivateChatContainer(groupNode)) ? groupNode : null;
                  if (validGroupNode) {
                    if (!rawSenderLabel) rawSenderLabel = extractSenderRaw(validGroupNode);
                    if (!timestamp) timestamp = extractTimestamp(validGroupNode);
                  }
                  var metaSource = (validGroupNode && !extractSenderRaw(node)) ? validGroupNode : node;

                  var sender = '';
                  var senderId = null;
                  var isSelf = false;
                  var isInstructor = false;

                  if (rawSenderLabel) {
                    sender = stripRoleSuffix(rawSenderLabel);
                    var normSender = normText(sender);
                    senderId = resolveSenderId(node, normSender) || (metaSource !== node ? resolveSenderId(metaSource, normSender) : null);
                    var selfByAttr = (node.getAttribute('data-is-self') === 'true') || (metaSource.getAttribute('data-is-self') === 'true') || /\(\s*(?:you|شما)\s*\)/i.test(rawSenderLabel);
                    isSelf = selfByAttr ||
                             (!!activeCurrentUserId && !!senderId && senderId === activeCurrentUserId) ||
                             (!!activeCurrentUser && !!normSender && normSender === activeCurrentUser) ||
                             (!!normConfiguredUser && !!normSender && normSender === normConfiguredUser);
                    var roleAttr = ((node.getAttribute('data-role') || metaSource.getAttribute('data-role') || '')).toUpperCase();
                    var badgeMod = roleAttr === 'MODERATOR' ||
                                   /\(\s*(?:moderator|presenter|مدیر|ناظر|ارائه‌دهنده|ارائه دهنده|استاد)\s*\)/i.test(rawSenderLabel) ||
                                   !!metaSource.querySelector('[data-test*="moderator" i], [data-test*="presenter" i], [class*="moderator" i], [class*="presenter" i], [aria-label*="moderator" i], [aria-label*="presenter" i], [aria-label*="مدیر"], [aria-label*="ارائه"], [aria-label*="استاد"]');
                    isInstructor = badgeMod ||
                                   (!!senderId && !!(modCache.ids && modCache.ids[senderId])) ||
                                   (!!normSender && !!(modCache.names && modCache.names[normSender]));
                    lastSender = sender;
                    lastSenderId = senderId;
                    lastSenderIsSelf = isSelf;
                    lastSenderIsInstructor = isInstructor;
                  } else if (lastSender) {
                    sender = lastSender;
                    senderId = lastSenderId;
                    isSelf = lastSenderIsSelf;
                    isInstructor = lastSenderIsInstructor;
                  }

                  var normSenderForFp = normText(sender);
                  var fingerprint = computeStableFingerprint(node, normSenderForFp, timestamp, text);
                  processedNodes.add(node);
                  if (seenFingerprints.has(fingerprint)) continue;
                  seenFingerprints.add(fingerprint);

                  emitMessage({
                    id: fingerprint,
                    senderId: senderId,
                    sender: sender,
                    text: text,
                    timestamp: timestamp,
                    isSelf: isSelf,
                    isInstructor: isInstructor,
                    isPreJoin: !!isPreJoin
                  });
                }
              }

              function scheduleContainerScan(isPreJoin) {
                if (scanTimer) clearTimeout(scanTimer);
                scanTimer = setTimeout(function() {
                  scanTimer = null;
                  if (currentContainer && document.body && document.body.contains(currentContainer)) {
                    scanContainer(currentContainer, isPreJoin);
                  }
                }, DEBOUNCE_MS);
              }

              function attachToPublicChatContainer() {
                var nextContainer = findPublicChatContainer();
                if (nextContainer === currentContainer) return;
                if (containerObserver) {
                  try { containerObserver.disconnect(); } catch (e) {}
                  containerObserver = null;
                }
                if (scanTimer) {
                  clearTimeout(scanTimer);
                  scanTimer = null;
                }
                currentContainer = nextContainer;
                // Reset grouping state on container mount/remount
                lastSender = '';
                lastSenderId = null;
                lastSenderIsSelf = false;
                lastSenderIsInstructor = false;
                if (!currentContainer) return;
                containerObserver = new MutationObserver(function() {
                  scheduleContainerScan(false);
                });
                containerObserver.observe(currentContainer, { childList: true, subtree: true });
                scanContainer(currentContainer, true);
              }

              try {
                if (!document.body) {
                  window.__uiLmsChatObserverInstalled = false;
                  return 'no_body';
                }
                refreshUserCache();
                attachToPublicChatContainer();
                mountObserver = new MutationObserver(function() {
                  if (mountTimer) clearTimeout(mountTimer);
                  mountTimer = setTimeout(function() {
                    mountTimer = null;
                    attachToPublicChatContainer();
                  }, DEBOUNCE_MS);
                });
                mountObserver.observe(document.body, { childList: true, subtree: true });
                return 'installed';
              } catch (e) {
                window.__uiLmsChatObserverInstalled = false;
                return 'error';
              }
            })();
        """.trimIndent()
    }

    /**
     * Backwards-compatible alias for installing the public chat observer with no explicit user name.
     */
    val INSTALL_CHAT_OBSERVER_JS: String by lazy { buildInstallChatObserverJs("") }

    /**
     * Fits the presentation slide cleanly inside the viewport by scrolling to top,
     * dispatching a resize event, and clicking the inactive fitToWidth control if present.
     */
    val FIT_SLIDE_TO_SCREEN_JS: String = """
        (function() {
          window.scrollTo(0, 0);
          try { window.dispatchEvent(new Event('resize')); } catch (e) {}
          var selectors = [
            'button[data-test="fitToWidth"]',
            '[data-test="fitToWidth"]',
            'button[aria-label*="Fit to width" i]',
            'button[aria-label*="متناسب با عرض"]'
          ];
          for (var i = 0; i < selectors.length; i++) {
            var btn = document.querySelector(selectors[i]);
            if (!btn || btn.disabled) continue;
            var r = btn.getBoundingClientRect();
            if (r.width === 0 || r.height === 0) continue;
            var pressed = (btn.getAttribute('aria-pressed') || '').toLowerCase() === 'true';
            var cls = (btn.className && typeof btn.className === 'string') ? btn.className.toLowerCase() : '';
            var isActive = pressed || cls.includes('active') || cls.includes('selected');
            if (isActive) return 'already_active';
            btn.click();
            try { window.dispatchEvent(new Event('resize')); } catch (e) {}
            return 'clicked_fit_to_width';
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Safely fills and sends a public chat message using JSONObject.quote to prevent script injection.
     * Note: caller MUST ensure the mobile chat panel is open first via [OPEN_CHAT_PANEL_JS].
     */
    fun buildSendChatMessageJs(messageText: String): String {
        val quoted = JSONObject.quote(messageText)
        return """
            (function() {
              function isPrivateEl(el) {
                if (!el) return false;
                if (el.closest && el.closest('[data-test*="privateChat" i], [data-test*="private-chat" i], [data-chat-type="private" i], [id*="privateChat" i]')) return true;
                var cur = el;
                while (cur) {
                  var aria = ((cur.getAttribute && cur.getAttribute('aria-label')) || '').toLowerCase();
                  if (aria && (aria.includes('private chat') || aria.includes('چت خصوصی') || aria.includes('گفتگوی خصوصی'))) return true;
                  cur = cur.parentElement;
                }
                return false;
              }
              function firstPublic(selector) {
                var list = document.querySelectorAll(selector);
                for (var i = 0; i < list.length; i++) {
                  if (!isPrivateEl(list[i])) return list[i];
                }
                return null;
              }
              var text = $quoted;
              var input = firstPublic('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
              if (!input) return 'no_input';
              var r = input.getBoundingClientRect();
              if (r.width === 0 || r.height === 0) return 'panel_closed';
              input.focus();
              var nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value') ||
                                 Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
              if (nativeSetter && nativeSetter.set) {
                nativeSetter.set.call(input, text);
              } else {
                input.value = text;
              }
              input.dispatchEvent(new Event('input', { bubbles: true }));
              input.dispatchEvent(new Event('change', { bubbles: true }));
              var formScope = input.form || input.closest('form') || document;
              var sendCandidates = formScope.querySelectorAll('button[data-test="sendMessageButton"], button[aria-label*="Send" i], button[aria-label*="ارسال"], button[type="submit"]');
              var sendBtn = null;
              for (var j = 0; j < sendCandidates.length; j++) {
                if (!isPrivateEl(sendCandidates[j])) { sendBtn = sendCandidates[j]; break; }
              }
              if (sendBtn && !sendBtn.disabled) {
                sendBtn.click();
                return 'clicked_send';
              }
              input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true }));
              return 'pressed_enter';
            })();
        """.trimIndent()
    }

    /**
     * Verifies whether the previously submitted message actually left the input box
     * or appeared in the visible public chat message list.
     */
    fun buildVerifyChatMessageSentJs(messageText: String): String {
        val quoted = JSONObject.quote(messageText.trim())
        return """
            (function() {
              function isPrivateEl(el) {
                if (!el) return false;
                if (el.closest && el.closest('[data-test*="privateChat" i], [data-test*="private-chat" i], [data-chat-type="private" i], [id*="privateChat" i]')) return true;
                var cur = el;
                while (cur) {
                  var aria = ((cur.getAttribute && cur.getAttribute('aria-label')) || '').toLowerCase();
                  if (aria && (aria.includes('private chat') || aria.includes('چت خصوصی') || aria.includes('گفتگوی خصوصی'))) return true;
                  cur = cur.parentElement;
                }
                return false;
              }
              var target = $quoted;
              var inputs = document.querySelectorAll('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
              var input = null;
              for (var k = 0; k < inputs.length; k++) {
                if (!isPrivateEl(inputs[k])) { input = inputs[k]; break; }
              }
              var inputVal = input ? (input.value || '').trim() : '';
              var msgs = Array.from(document.querySelectorAll('[data-test="chatUserMessageText"], [data-test="msgItem"], .chat-message, [class*="messageText"]'));
              for (var i = msgs.length - 1; i >= 0; i--) {
                if (isPrivateEl(msgs[i])) continue;
                var txt = (msgs[i].innerText || msgs[i].textContent || '').trim();
                if (txt && txt.includes(target)) return 'verified_in_list';
              }
              if (input && inputVal === '') return 'verified_cleared';
              return 'unverified';
            })();
        """.trimIndent()
    }

    /**
     * Reads short visible text snippet to detect LMS 404 pages («صفحه مورد نظر یافت نشد»).
     */
    val READ_PAGE_TEXT_JS: String = """
        (function() {
          try {
            return (document.title + ' ' + (document.body ? document.body.innerText : '')).slice(0, 600);
          } catch (e) {
            return '';
          }
        })();
    """.trimIndent()
}
