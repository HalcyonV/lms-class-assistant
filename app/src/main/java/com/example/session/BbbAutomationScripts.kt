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
          function norm(s) { return (s || '').replace(/\u200c/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase(); }
          function isVis(el) {
            if (!el) return false;
            var r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
          }
          function btnLabel(el) {
            return norm((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('data-test') || '') + ' ' + (el.getAttribute('title') || ''));
          }
          var bodyEl = document.body;
          var bodyText = (bodyEl ? (bodyEl.innerText || '') : '').trim();
          var bodyNorm = norm(bodyText);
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

          var isWaitingForClass = (bodyNorm.includes('هنوز بیش از') && (bodyNorm.includes('تا شروع') || bodyNorm.includes('باقی مانده'))) ||
                                  bodyNorm.includes('تا شروع برگزاری باقی مانده') ||
                                  bodyNorm.includes('در شروع زمان برگزاری وارد جلسه شوید') ||
                                  bodyNorm.includes('جلسه هنوز شروع نشده') ||
                                  bodyNorm.includes('زمان شروع جلسه فرا نرسیده') ||
                                  bodyNorm.includes('منتظر شروع جلسه') ||
                                  bodyNorm.includes('waiting for the meeting to start') ||
                                  bodyNorm.includes('has not started yet');

          var hasMeetingEndedText = !isWaitingForClass && (
                                    bodyNorm.includes('جلسه پایان یافته') ||
                                    bodyNorm.includes('جلسه به پایان رسید') ||
                                    bodyNorm.includes('کلاس پایان یافته') ||
                                    bodyNorm.includes('کلاس به پایان رسید') ||
                                    bodyNorm.includes('اتاق بسته شد') ||
                                    bodyNorm.includes('meeting has ended') ||
                                    bodyNorm.includes('this meeting has ended') ||
                                    bodyNorm.includes('session has ended') ||
                                    bodyNorm.includes('the meeting was ended'));

          var hasErrorText = !isWaitingForClass && (
                             bodyNorm.includes('صفحه مورد نظر یافت نشد') ||
                             hasMeetingEndedText ||
                             bodyNorm.includes('failed to join') ||
                             bodyNorm.includes('unable to connect') ||
                             bodyNorm.includes('could not connect') ||
                             bodyNorm.includes('invalid session') ||
                             bodyNorm.includes('session token') ||
                             bodyNorm.includes('توکن نامعتبر') ||
                             bodyNorm.includes('نشست نامعتبر') ||
                             bodyNorm.includes('browser not supported') ||
                             bodyNorm.includes('update your browser') ||
                             bodyNorm.includes('مرورگر پشتیبانی') ||
                             bodyNorm.includes('404 not found') ||
                             bodyNorm.includes('error 404'));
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
     * Opens the mobile BBB Public Chat side panel step by step:
     * 1. Returns 'already_open' if the public chat input is already visible.
     * 2. Clicks Public Chat button if visible ('clicked_public_chat').
     * 3. Otherwise clicks mobile Users / sidebar toggle button ('clicked_users_drawer').
     * Explicitly refuses microphone, webcam, screen share, echo test, and leave-audio buttons.
     */
    val OPEN_CHAT_PANEL_JS: String = """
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
                   t.includes('echo test') || t.includes('تست اکو') ||
                   t.includes('leave audio') || t.includes('خروج از صوت') ||
                   t.includes('logout') || t.includes('خروج');
          }
          var input = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
          if (isVisible(input)) return 'already_open';

          // Step 1: Prefer explicit Public Chat button (works on desktop and once mobile drawer is open)
          var chatBtnSelectors = [
            '[data-test="chatButton"]',
            '[data-test="publicChat"]',
            '[data-test="chatTitle"]',
            'button[aria-label*="Public Chat" i]',
            'button[aria-label*="چت عمومی"]',
            'button[aria-label*="گفتگوی عمومی"]'
          ];
          for (var s = 0; s < chatBtnSelectors.length; s++) {
            var el = document.querySelector(chatBtnSelectors[s]);
            if (isVisible(el)) {
              el.click();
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
     * Installs a DOM MutationObserver watching public chat messages and forwarding them to Kotlin.
     */
    val INSTALL_CHAT_OBSERVER_JS: String = """
        (function() {
          if (window.__uiLmsChatObserverInstalled) return 'already';
          window.__uiLmsChatObserverInstalled = true;
          var seen = new Set();
          function emitMessages() {
            var nodes = document.querySelectorAll('[data-test="chatUserMessageText"], [data-test="msgItem"], .chat-message, [class*="messageText"]');
            nodes.forEach(function(node, idx) {
              var text = (node.innerText || node.textContent || '').trim();
              if (!text || text.length > 500) return;
              var id = node.getAttribute('data-msg-id') || (idx + ':' + text.slice(0, 60));
              if (seen.has(id)) return;
              seen.add(id);
              var container = node.closest('[data-test="chatMessage"], li, [class*="item"]') || node.parentElement;
              var senderEl = container ? container.querySelector('[data-test="chatUserMessageName"], [class*="name"], strong') : null;
              var sender = senderEl ? (senderEl.innerText || '').trim() : 'شرکت‌کننده';
              if (window.AndroidBbbBridge && window.AndroidBbbBridge.onChatMessage) {
                window.AndroidBbbBridge.onChatMessage(id, sender, text);
              }
            });
          }
          try {
            if (!document.body) return 'no_body';
            var observer = new MutationObserver(function() { emitMessages(); });
            observer.observe(document.body, { childList: true, subtree: true });
            emitMessages();
            return 'installed';
          } catch (e) {
            window.__uiLmsChatObserverInstalled = false;
            return 'error';
          }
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
              var text = $quoted;
              var input = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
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
              var sendBtn = document.querySelector('button[data-test="sendMessageButton"], button[aria-label*="Send" i], button[aria-label*="ارسال"], form button[type="submit"], button[type="submit"]');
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
              var target = $quoted;
              var input = document.querySelector('#message-input, textarea[data-test="messageInput"], textarea[placeholder*="chat" i], textarea[placeholder*="پیام"]');
              var inputVal = input ? (input.value || '').trim() : '';
              var msgs = Array.from(document.querySelectorAll('[data-test="chatUserMessageText"], [data-test="msgItem"], .chat-message, [class*="messageText"]'));
              for (var i = msgs.length - 1; i >= 0; i--) {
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
