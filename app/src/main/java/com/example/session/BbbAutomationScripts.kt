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
 * - Never clicks Microphone, Webcam, Screen Share, Echo Test, Leave Audio, «بستن پیوستن به صدا»,
 *   «بستن چگونه می‌خواهید صدای خود را متصل کنید؟», «فعالسازی صدا», or «تغییر دستگاه صوتی» controls.
 * - Clicks «تنها شنونده» ONLY when inside the «چگونه می‌خواهید صدای خود را متصل کنید؟» /
 *   «نحوهٔ پیوستن به صدا را انتخاب کنید» audio modal.
 * - Opens the mobile Public Chat side panel automatically before sending greeting or quick comments,
 *   never clicking «پنهان‌سازی گپ عمومی» or private chat entries («گپ خصوصی»).
 */
object BbbAutomationScripts {

    /**
     * Shared Persian/Arabic normalization helper used by ALL scripts for both page text and
     * selector strings: maps ي/ى/ے→ی, ك→ک, ة→ه, strips Arabic diacritics (اعراب) including
     * hamza-on-yeh U+0654 («ٔ»), removes Bidi controls, converts NBSP/ZWSP/ZWNJ to space,
     * collapses whitespace, trims, and lowercases.
     */
    private val NORM_TEXT_JS_FN: String = """
          function normText(s) {
            return (s || '')
              .replace(/[يىے]/g, 'ی')
              .replace(/ك/g, 'ک')
              .replace(/ة/g, 'ه')
              .replace(/[\u0610-\u061a\u064b-\u065f\u0670\u06d6-\u06ed]/g, '')
              .replace(/[\u00ad\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, '')
              .replace(/[\u00a0\u200b\u200c]/g, ' ')
              .replace(/\s+/g, ' ')
              .trim()
              .toLowerCase();
          }
          function includesNorm(haystack, needle) {
            var n = normText(needle);
            if (!n) return false;
            return normText(haystack).includes(n);
          }
    """.trimIndent()

    /**
     * Shared visibility helper checking bounding rect plus computed display/visibility/opacity.
     * Kept free of audio/mic/camera keywords so it can be embedded in FIT_SLIDE_TO_SCREEN_JS.
     */
    private val VISIBILITY_JS_FN: String = """
          function isElementVisible(el) {
            if (!el) return false;
            var r = el.getBoundingClientRect();
            if (!r || r.width <= 0 || r.height <= 0) return false;
            try {
              if (window.getComputedStyle && el.nodeType === 1) {
                var st = window.getComputedStyle(el);
                if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') <= 0)) {
                  return false;
                }
              }
            } catch (e) {}
            return true;
          }
    """.trimIndent()

    /**
     * Shared helper recognizing the BigBlueButton audio modal in both Persian title variants
     * and checking whether an element lives inside an open/present audio modal.
     */
    private val AUDIO_MODAL_JS_FN: String = """
          function isAudioModalEl(el) {
            if (!el || !isElementVisible(el)) return false;
            var dt = (el.getAttribute && el.getAttribute('data-test') || '').toLowerCase();
            if (dt === 'audiomodal') return true;
            var t = normText((el.innerText || '') + ' ' + ((el.getAttribute && el.getAttribute('aria-label')) || ''));
            if (t.includes(normText('چگونه می‌خواهید صدای خود را متصل کنید')) ||
                t.includes(normText('نحوهٔ پیوستن به صدا را انتخاب کنید')) ||
                t.includes('how would you like to join the audio')) {
              return true;
            }
            if (el.querySelector) {
              var loBtn = el.querySelector('[data-test="listenOnlyBtn"]');
              var micBtn = el.querySelector('[data-test="microphoneBtn"]');
              if (isElementVisible(loBtn) || isElementVisible(micBtn)) return true;
              var closeBtns = el.querySelectorAll('button[data-test="closeModal"], button[aria-label]');
              for (var cb = 0; cb < closeBtns.length; cb++) {
                var c = closeBtns[cb];
                if (!isElementVisible(c)) continue;
                var cAria = normText(c.getAttribute('aria-label') || '');
                if (cAria.includes(normText('بستن چگونه می‌خواهید صدای خود را متصل کنید')) ||
                    cAria.includes(normText('بستن پیوستن به صدا'))) {
                  return true;
                }
              }
            }
            return false;
          }
          function isInsideAudioModal(el) {
            if (!el) return false;
            if (el.closest && el.closest('[data-test="audioModal"]')) return true;
            var cur = el;
            while (cur) {
              if (cur.getAttribute && (cur.getAttribute('data-test') || '').toLowerCase() === 'audiomodal') {
                return true;
              }
              if (cur.getAttribute && cur.getAttribute('role') === 'dialog' && isAudioModalEl(cur)) {
                return true;
              }
              cur = cur.parentElement;
            }
            return false;
          }
    """.trimIndent()

    /**
     * Shared public-chat-only helper that rejects private chats («گپ خصوصی», «چت خصوصی», etc.).
     */
    private val PRIVATE_CHAT_JS_FN: String = """
          function isPrivateChatEl(el) {
            if (!el) return false;
            if (el.closest && el.closest('[data-test*="privateChat" i], [data-test*="private-chat" i], [data-chat-type="private" i], [id*="privateChat" i]')) return true;
            var cur = el;
            while (cur) {
              var aria = normText((cur.getAttribute && cur.getAttribute('aria-label')) || '');
              if (aria && (aria.includes('private chat') || aria.includes(normText('گپ خصوصی')) || aria.includes(normText('چت خصوصی')) || aria.includes(normText('گفتگوی خصوصی')))) {
                return true;
              }
              cur = cur.parentElement;
            }
            var ownLbl = normText((el.innerText || '') + ' ' + ((el.getAttribute && el.getAttribute('aria-label')) || '') + ' ' + ((el.getAttribute && el.getAttribute('data-test')) || '') + ' ' + ((el.getAttribute && el.getAttribute('title')) || ''));
            return ownLbl.includes('private chat') || ownLbl.includes('privatechat') ||
                   ownLbl.includes(normText('گپ خصوصی')) ||
                   ownLbl.includes(normText('چت خصوصی')) ||
                   ownLbl.includes(normText('گفتگوی خصوصی'));
          }
    """.trimIndent()

    /**
     * Inspects live BBB DOM to verify actual room entry, slides/users visibility,
     * audio connection state (connected_listen_only vs connecting vs modal_open vs disconnected),
     * modal blocking state, chat panel state, and honest DOM diagnostics when html5client is still booting.
     */
    val INSPECT_BBB_ROOM_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          $AUDIO_MODAL_JS_FN
          $PRIVATE_CHAT_JS_FN
          function norm(s) { return normText(s); }
          function isVis(el) { return isElementVisible(el); }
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
          function isPublicChatInputEl(el) {
            if (!el || !isVis(el) || isPrivateChatEl(el)) return false;
            var id = (el.id || '').toLowerCase();
            var dt = (el.getAttribute('data-test') || '').toLowerCase();
            var aria = norm(el.getAttribute('aria-label') || '');
            var ph = norm(el.getAttribute('placeholder') || '');
            return id === 'message-input' ||
                   dt === 'messageinput' ||
                   aria.includes(norm('ورودی پیام برای گپ گپ عمومی')) ||
                   ph.includes(norm('پیام گپ عمومی')) ||
                   ph.includes('chat') ||
                   ph.includes(norm('پیام'));
          }
          function isAudioModalContainer(dialog) {
            return isAudioModalEl(dialog);
          }
          function isSessionDetailsModalOpen() {
            var detailsModals = document.querySelectorAll('[data-test="sessionDetailsModal"]');
            for (var dm = 0; dm < detailsModals.length; dm++) {
              if (isVis(detailsModals[dm])) return true;
            }
            var targetClose = norm('بستن جزئیات جلسه');
            var allBtns = document.querySelectorAll('button[aria-label]');
            for (var m = 0; m < allBtns.length; m++) {
              var mb = allBtns[m];
              if (!isVis(mb) || isInsideAudioModal(mb)) continue;
              if (norm(mb.getAttribute('aria-label') || '') === targetClose) {
                return true;
              }
            }
            return false;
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

          var hasSlides = !!document.querySelector('[data-test="presentationContainer"], [data-test="prevSlide"], [data-test="nextSlide"], [data-test="skipSlide"], [data-test="fitToWidthButton"], [data-test="whiteboard"], .tl-container, svg.presentation, [id*="whiteboard"], [class*="presentation"], canvas');
          var hasUsersList = !!document.querySelector('[data-test="toggleUserList"], [data-test="userList"], [data-test="userListToggleButton"], [data-test="toggleUserListButton"], [data-test="userListContent"]');

          var chatInputVisible = false;
          var inputCandidates = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input[type="text"], input:not([type="hidden"])');
          for (var ci = 0; ci < inputCandidates.length; ci++) {
            if (isPublicChatInputEl(inputCandidates[ci])) {
              chatInputVisible = true;
              break;
            }
          }

          var dialogs = Array.from(document.querySelectorAll('[data-test="audioModal"], [role="dialog"]'));
          var modalOpen = false;
          for (var di = 0; di < dialogs.length; di++) {
            if (isAudioModalContainer(dialogs[di])) {
              modalOpen = true;
              break;
            }
          }
          var sessionDetailsOpen = isSessionDetailsModalOpen();
          var modalBlocking = modalOpen || sessionDetailsOpen;

          var audioConnectedListenOnly = false;
          var hasSwitchAudioDeviceBtnVisible = false;
          var audioConnecting = nonChatNorm.includes(norm('درحال اتصال به صدا')) || nonChatNorm.includes(norm('در حال اتصال به صدا'));
          var audioDisconnected = false;
          var chatToggleAvailable = false;
          var usersToggleAvailable = false;

          var primaryUsersToggle = document.querySelector('button[data-test="toggleUserList"], [data-test="toggleUserList"]');
          if (isVis(primaryUsersToggle)) {
            usersToggleAvailable = true;
          }

          var hasConnectedToast = nonChatNorm.includes(norm('شما با موفقیت به صدا متصل شدید'));
          if (hasConnectedToast) {
            window.__uiLmsAudioConnectedConfirmed = true;
            audioConnectedListenOnly = true;
          }

          var buttons = Array.from(document.querySelectorAll('button, [role="button"]'));
          for (var i = 0; i < buttons.length; i++) {
            var b = buttons[i];
            if (!isVis(b)) continue;
            var lbl = btnLabel(b);
            if (!lbl) continue;
            var inAudioModal = isInsideAudioModal(b);
            if (lbl.includes(norm('درحال اتصال به صدا')) || lbl.includes(norm('در حال اتصال به صدا'))) {
              audioConnecting = true;
            }
            if (!inAudioModal && (
                lbl.includes('leave audio') || lbl.includes('leaveaudio') ||
                lbl.includes('leavelistenonly') || lbl.includes('leave listen only') ||
                lbl.includes(norm('خروج از صوت')) || lbl.includes(norm('قطع صوت')) ||
                lbl.includes(norm('تغییر دستگاه صوتی')))) {
              audioConnectedListenOnly = true;
              if (lbl.includes(norm('تغییر دستگاه صوتی'))) {
                hasSwitchAudioDeviceBtnVisible = true;
              }
            }
            var dtAttr = (b.getAttribute('data-test') || '').toLowerCase();
            if (!inAudioModal && (
                dtAttr === 'joinaudio' ||
                lbl.includes('join audio') || lbl.includes('joinaudio') ||
                lbl.includes(norm('پیوستن به صدا')) ||
                lbl.includes(norm('پیوستن به صوت جلسه')) || lbl.includes(norm('پیوستن به صوت')) ||
                lbl.includes(norm('فعالسازی صدا')) || lbl.includes(norm('اتصال صوتی')))) {
              audioDisconnected = true;
            }
            if (!isPrivateChatEl(b) && !lbl.includes(norm('بستن')) && !lbl.includes(norm('پنهان‌سازی')) &&
                (lbl.includes('public chat') || lbl.includes('chatbutton') ||
                 lbl.includes(norm('گپ عمومی')) || lbl.includes(norm('چت عمومی')) || lbl.includes(norm('گفتگوی عمومی')))) {
              chatToggleAvailable = true;
            }
            if (dtAttr === 'toggleuserlist' ||
                lbl.includes('userlisttoggle') || lbl.includes('toggleuserlist') || lbl.includes('toggle user list') ||
                lbl.includes(norm('تغییر وضعیت نمایش کاربران و پیام‌ها')) ||
                lbl.includes('users') || lbl.includes(norm('کاربران')) || lbl.includes(norm('فهرست کاربران'))) {
              usersToggleAvailable = true;
            }
          }

          // Fallback check: ONLY leaveAudio / leaveListenOnly outside audioModal (never listenOnlyBtn inside modal)
          if (!audioConnectedListenOnly) {
            var loBadges = document.querySelectorAll('[data-test="leaveAudio"], [data-test="leaveListenOnly"]');
            for (var lb = 0; lb < loBadges.length; lb++) {
              if (isVis(loBadges[lb]) && !isInsideAudioModal(loBadges[lb])) {
                audioConnectedListenOnly = true;
                break;
              }
            }
          }

          if (modalOpen || (audioDisconnected && !hasSwitchAudioDeviceBtnVisible)) {
            window.__uiLmsAudioConnectedConfirmed = false;
          }

          var audioState = 'unknown';
          if (audioConnecting) audioState = 'connecting';
          else if (audioConnectedListenOnly || (!modalOpen && !!window.__uiLmsAudioConnectedConfirmed)) audioState = 'connected_listen_only';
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
            hasMeetingEndedText: hasMeetingEndedText,
            modalBlocking: modalBlocking,
            sessionDetailsOpen: sessionDetailsOpen
          });
        })();
    """.trimIndent()

    /**
     * Strictly finds and clicks BigBlueButton's ReactModal «جزئیات جلسه» close button
     * matching «بستن جزئیات جلسه» via normalized comparison (preserving exact selector fast path).
     * Never touches Public Chat panel, Audio Modal, or Users list drawer.
     */
    val DISMISS_SESSION_DETAILS_MODAL_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          $AUDIO_MODAL_JS_FN
          function isVisible(el) {
            if (!el || el.disabled) return false;
            return isElementVisible(el);
          }
          function isProtectedDialog(dialog) {
            if (!dialog) return false;
            var dt = (dialog.getAttribute('data-test') || '').toLowerCase();
            if (dt === 'audiomodal' || dt === 'userlist' || dt === 'userlistcontent' || dt === 'publicchat' || dt === 'chat') return true;
            if (dialog.querySelector('#message-input, [data-test="messageInput"], [data-test="audioModal"], [data-test="userListContent"]')) return true;
            return false;
          }
          var targetLabel = normText('بستن جزئیات جلسه');
          // Priority 1: [data-test="closeModal"] strictly inside visible [data-test="sessionDetailsModal"]
          var detailsModals = Array.from(document.querySelectorAll('[data-test="sessionDetailsModal"]'));
          for (var d = 0; d < detailsModals.length; d++) {
            var modal = detailsModals[d];
            if (!isElementVisible(modal) || isInsideAudioModal(modal)) continue;
            var scopedBtns = Array.from(modal.querySelectorAll('button[data-test="closeModal"], button[aria-label="بستن جزئیات جلسه"], button[aria-label]'));
            for (var sb = 0; sb < scopedBtns.length; sb++) {
              var sBtn = scopedBtns[sb];
              if (!isVisible(sBtn) || isInsideAudioModal(sBtn)) continue;
              if (normText(sBtn.getAttribute('aria-label') || '') !== targetLabel) continue;
              var sDialog = sBtn.closest('[role="dialog"]');
              if (isProtectedDialog(sDialog)) continue;
              sBtn.click();
              return 'clicked';
            }
          }
          // Priority 2: exact aria-label="بستن جزئیات جلسه" strictly outside audioModal and protected dialogs
          var selector = 'button[aria-label="بستن جزئیات جلسه"]';
          var buttons = Array.from(document.querySelectorAll(selector));
          if (buttons.length === 0) {
            buttons = Array.from(document.querySelectorAll('button[aria-label]')).filter(function(el) {
              return normText(el.getAttribute('aria-label') || '') === targetLabel;
            });
          }
          for (var i = 0; i < buttons.length; i++) {
            var btn = buttons[i];
            if (!isVisible(btn) || isInsideAudioModal(btn)) continue;
            var dialog = btn.closest('[role="dialog"]');
            if (isProtectedDialog(dialog)) continue;
            btn.click();
            return 'clicked';
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Verifies whether the «جزئیات جلسه» ReactModal is still open by checking for a visible
     * [data-test="sessionDetailsModal"] or a visible button matching exact normalized
     * «بستن جزئیات جلسه» outside audioModal.
     */
    val IS_SESSION_DETAILS_MODAL_OPEN_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          $AUDIO_MODAL_JS_FN
          var targetLabel = normText('بستن جزئیات جلسه');
          var detailsModals = Array.from(document.querySelectorAll('[data-test="sessionDetailsModal"]'));
          for (var d = 0; d < detailsModals.length; d++) {
            if (isElementVisible(detailsModals[d]) && !isInsideAudioModal(detailsModals[d])) return 'open';
          }
          var selector = 'button[aria-label="بستن جزئیات جلسه"]';
          var buttons = Array.from(document.querySelectorAll(selector));
          if (buttons.length === 0) {
            buttons = Array.from(document.querySelectorAll('button[aria-label]')).filter(function(el) {
              return normText(el.getAttribute('aria-label') || '') === targetLabel;
            });
          }
          for (var i = 0; i < buttons.length; i++) {
            var btn = buttons[i];
            if (isElementVisible(btn) && !isInsideAudioModal(btn)) return 'open';
          }
          return 'closed';
        })();
    """.trimIndent()

    /**
     * Safely joins audio in listen-only mode:
     * - Returns 'already_connected' if «شما با موفقیت به صدا متصل شدید», persisted confirmation
     *   flag without an open audio modal, «تغییر دستگاه صوتی», or leaveListenOnly/leave audio is present.
     * - Returns 'connecting' without clicking anything if «درحال اتصال به صدا» is shown.
     * - Clicks [data-test="listenOnlyBtn"] / «تنها شنونده» ONLY when inside the audio modal
     *   («چگونه می‌خواهید صدای خود را متصل کنید؟» / «نحوهٔ پیوستن به صدا را انتخاب کنید»).
     * - Explicitly refuses microphone, «بستن چگونه می‌خواهید صدای خود را متصل کنید؟»,
     *   «بستن پیوستن به صدا», «فعالسازی صدا», «تغییر دستگاه صوتی», webcam, screen share,
     *   echo test, raise hand, reactions, leave/logout, and minimize controls.
     */
    val TRY_JOIN_LISTEN_ONLY_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          $AUDIO_MODAL_JS_FN
          function norm(s) { return normText(s); }
          function isVisible(el) {
            if (!el || el.disabled) return false;
            return isElementVisible(el);
          }
          function forbidden(t) {
            return t.includes('microphone') || t.includes('microphonebtn') ||
                   t.includes(norm('میکروفون')) || t.includes(norm('میکروفن')) ||
                   t.includes('joinvideo') || t.includes(norm('هم رسانی دوربین')) ||
                   t.includes('webcam') || t.includes(norm('وبکم')) || t.includes(norm('وب کم')) ||
                   t.includes('camera') || t.includes(norm('دوربین')) ||
                   t.includes('share screen') || t.includes(norm('اشتراک صفحه')) ||
                   t.includes('echo test') || t.includes(norm('تست اکو')) || t.includes(norm('تست صدا')) ||
                   t.includes('leave audio') || t.includes('leaveaudio') ||
                   t.includes('leavelistenonly') || t.includes('leave listen only') ||
                   t.includes('leavemeetingdropdown') || t.includes(norm('ترک کردن')) ||
                   t.includes('directlogoutbutton') || t.includes('endmeetingbutton') ||
                   t.includes('minimizepresentation') || t.includes('closemodal') ||
                   t.includes(norm('خروج از صوت')) || t.includes(norm('قطع صوت')) || t.includes(norm('ترک صدا')) ||
                   t.includes(norm('بستن چگونه می‌خواهید صدای خود را متصل کنید')) ||
                   t.includes(norm('بستن پیوستن به صدا')) ||
                   t.includes(norm('فعالسازی صدا')) ||
                   t.includes(norm('تغییر دستگاه صوتی')) ||
                   t.includes('raisehandbtn') || t.includes('raise hand') ||
                   t.includes(norm('دست خود را بالا ببرید')) || t.includes(norm('بلند کردن دست')) ||
                   t.includes('reactionsbutton') || t.includes('reaction') || t.includes(norm('واکنش'));
          }
          function isAudioModal(el) {
            return isAudioModalEl(el);
          }
          var bodyNorm = norm(document.body ? (document.body.innerText || '') : '');
          // Connected toast check
          if (bodyNorm.includes(norm('شما با موفقیت به صدا متصل شدید'))) {
            window.__uiLmsAudioConnectedConfirmed = true;
            return 'already_connected';
          }
          var modals = Array.from(document.querySelectorAll('[data-test="audioModal"], [role="dialog"]'));
          var hasOpenAudioModal = false;
          for (var mo = 0; mo < modals.length; mo++) {
            if (isAudioModal(modals[mo])) {
              hasOpenAudioModal = true;
              break;
            }
          }
          var buttons = Array.from(document.querySelectorAll('button, [role="button"], a'));
          // If already connected («تغییر دستگاه صوتی», leaveListenOnly, leave audio outside modal), never click anything
          for (var k = 0; k < buttons.length; k++) {
            var bk = buttons[k];
            if (!isVisible(bk) || isInsideAudioModal(bk)) continue;
            var lk = norm((bk.innerText || '') + ' ' + (bk.getAttribute('aria-label') || '') + ' ' + (bk.getAttribute('data-test') || ''));
            if (lk.includes('leave audio') || lk.includes('leaveaudio') ||
                lk.includes('leavelistenonly') || lk.includes('leave listen only') ||
                lk.includes(norm('خروج از صوت')) || lk.includes(norm('قطع صوت')) ||
                lk.includes(norm('تغییر دستگاه صوتی'))) {
              window.__uiLmsAudioConnectedConfirmed = true;
              return 'already_connected';
            }
          }
          if (!hasOpenAudioModal && !!window.__uiLmsAudioConnectedConfirmed) {
            return 'already_connected';
          }
          // Transient connecting state: never click anything while connecting
          if (bodyNorm.includes(norm('درحال اتصال به صدا')) || bodyNorm.includes(norm('در حال اتصال به صدا'))) {
            return 'connecting';
          }
          for (var c = 0; c < buttons.length; c++) {
            var bc = buttons[c];
            if (!isVisible(bc)) continue;
            var lc = norm((bc.innerText || '') + ' ' + (bc.getAttribute('aria-label') || '') + ' ' + (bc.getAttribute('data-test') || ''));
            if (lc.includes(norm('درحال اتصال به صدا')) || lc.includes(norm('در حال اتصال به صدا'))) {
              return 'connecting';
            }
          }
          // Priority 1: Click [data-test="listenOnlyBtn"] / «تنها شنونده» ONLY when inside the open audio modal
          for (var m = 0; m < modals.length; m++) {
            var modal = modals[m];
            if (!isAudioModal(modal)) continue;
            var directLoBtns = Array.from(modal.querySelectorAll('button[data-test="listenOnlyBtn"], [data-test="listenOnlyBtn"]'));
            for (var d = 0; d < directLoBtns.length; d++) {
              var db = directLoBtns[d];
              if (!isVisible(db)) continue;
              var dLabel = norm((db.innerText || '') + ' ' + (db.getAttribute('aria-label') || '') + ' ' + (db.getAttribute('data-test') || ''));
              if (forbidden(dLabel)) continue;
              db.click();
              return 'clicked_listen_only';
            }
            var modalBtns = Array.from(modal.querySelectorAll('button, [role="button"], a'));
            for (var i = 0; i < modalBtns.length; i++) {
              var b = modalBtns[i];
              if (!isVisible(b)) continue;
              var label = norm((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-test') || ''));
              if (!label || forbidden(label)) continue;
              if (label.includes('listen only') || label.includes('listenonly') || label.includes(norm('تنها شنونده')) || label.includes(norm('فقط شنونده'))) {
                b.click();
                return 'clicked_listen_only';
              }
            }
          }
          if (hasOpenAudioModal) {
            return 'not_found';
          }
          // Priority 2: Bottom speaker [data-test="joinAudio"] / «پیوستن به صدا» / «پیوستن به صوت جلسه» (excludes «فعالسازی صدا»)
          var joinAudioDirect = Array.from(document.querySelectorAll('button[data-test="joinAudio"], [data-test="joinAudio"]'));
          for (var ja = 0; ja < joinAudioDirect.length; ja++) {
            var jab = joinAudioDirect[ja];
            if (!isVisible(jab) || isInsideAudioModal(jab)) continue;
            var jaLbl = norm((jab.innerText || '') + ' ' + (jab.getAttribute('aria-label') || '') + ' ' + (jab.getAttribute('data-test') || ''));
            if (forbidden(jaLbl)) continue;
            jab.click();
            return 'clicked_join_audio';
          }
          for (var j = 0; j < buttons.length; j++) {
            var bj = buttons[j];
            if (!isVisible(bj) || isInsideAudioModal(bj)) continue;
            var lj = norm((bj.innerText || '') + ' ' + (bj.getAttribute('aria-label') || '') + ' ' + (bj.getAttribute('data-test') || ''));
            if (!lj || forbidden(lj)) continue;
            if (lj.includes('join audio') || lj.includes('joinaudio') ||
                lj.includes(norm('پیوستن به صدا')) ||
                lj.includes(norm('پیوستن به صوت جلسه')) || lj.includes(norm('پیوستن به صوت')) ||
                lj.includes(norm('اتصال صوتی'))) {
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
          $NORM_TEXT_JS_FN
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
     * Opens the mobile BBB Public Chat side panel step by step using exact LMS elements:
     * 1. Returns 'modal_blocking' immediately if an audio modal («نحوهٔ پیوستن به صدا را انتخاب کنید») or
     *    session details modal («بستن جزئیات جلسه») blocks the panel.
     * 2. Reports 'already_open' only when a non-private, enabled public chat input
     *    («ورودی پیام برای گپ گپ عمومی» / placeholder «پیام گپ عمومی») is visible
     *    ('chat_input_disabled' when it is visible but disabled).
     * 3. Clicks public-only «گپ عمومی» / «چت عمومی» (explicitly filtering OUT «گپ خصوصی» / private chat and
     *    FORBIDDING «پنهان‌سازی گپ عمومی» as an opener) -> 'clicked_public_chat'.
     * 4. Returns 'drawer_already_open' when the drawer is already open, so
     *    «تغییر وضعیت نمایش کاربران و پیام‌ها» is never toggled closed.
     * 5. Otherwise clicks «تغییر وضعیت نمایش کاربران و پیام‌ها» / Users toggle -> 'clicked_users_drawer';
     *    the caller's retry loop verifies with [CHECK_CHAT_READY_JS].
     *
     * Never clicks close/hide public chat ("پنهان‌سازی گپ عمومی"), private chats ("گپ خصوصی"),
     * logout, leave, audio, microphone, camera, or any modal close button.
     */
    val OPEN_CHAT_PANEL_JS: String = """
        (function() {
          $REFRESH_USER_CACHE_JS_FN
          $VISIBILITY_JS_FN
          $AUDIO_MODAL_JS_FN
          $PRIVATE_CHAT_JS_FN
          function norm(s) { return normText(s); }
          function isVisible(el) {
            if (!el || el.disabled) return false;
            return isElementVisible(el);
          }
          function isPrivateChat(el) { return isPrivateChatEl(el); }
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
            return t.includes('microphone') || t.includes('microphonebtn') ||
                   t.includes(norm('میکروفون')) || t.includes(norm('میکروفن')) ||
                   t.includes('joinvideo') || t.includes(norm('هم رسانی دوربین')) ||
                   t.includes('webcam') || t.includes(norm('وبکم')) || t.includes(norm('وب کم')) ||
                   t.includes('camera') || t.includes(norm('دوربین')) ||
                   t.includes('share screen') || t.includes(norm('اشتراک صفحه')) ||
                   t.includes('echo test') || t.includes(norm('تست اکو')) ||
                   t.includes('leave audio') || t.includes(norm('خروج از صوت')) ||
                   t.includes('leavemeetingdropdown') || t.includes('directlogoutbutton') || t.includes('endmeetingbutton') ||
                   t.includes('closemodal') || t.includes('raisehandbtn') || t.includes('reactionsbutton') ||
                   t.includes(norm('پنهان‌سازی گپ عمومی')) ||
                   t.includes(norm('پنهان‌سازی')) ||
                   t.includes(norm('پنهان')) || t.includes('hide') ||
                   t.includes('logout') || t.includes(norm('خروج'));
          }
          function hasBlockingModal() {
            var dialogs = Array.from(document.querySelectorAll('[data-test="audioModal"], [role="dialog"]'));
            for (var m = 0; m < dialogs.length; m++) {
              if (isAudioModalEl(dialogs[m])) return true;
            }
            var detailsModals = Array.from(document.querySelectorAll('[data-test="sessionDetailsModal"]'));
            for (var dm = 0; dm < detailsModals.length; dm++) {
              if (isElementVisible(detailsModals[dm]) && !isInsideAudioModal(detailsModals[dm])) return true;
            }
            var closeBtns = document.querySelectorAll('button[aria-label]');
            for (var k = 0; k < closeBtns.length; k++) {
              var cb = closeBtns[k];
              if (!isElementVisible(cb) || isInsideAudioModal(cb)) continue;
              if (norm(cb.getAttribute('aria-label') || '') === norm('بستن جزئیات جلسه')) return true;
            }
            return false;
          }
          function getPublicChatInputState() {
            var sawDisabled = false;
            var inputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input[type="text"], input:not([type="hidden"])');
            for (var ii = 0; ii < inputs.length; ii++) {
              var inp = inputs[ii];
              if (!isElementVisible(inp) || isPrivateChat(inp)) continue;
              var id = (inp.id || '').toLowerCase();
              var dt = (inp.getAttribute('data-test') || '').toLowerCase();
              var aria = norm(inp.getAttribute('aria-label') || '');
              var ph = norm(inp.getAttribute('placeholder') || '');
              var isChatInput = id === 'message-input' || dt === 'messageinput' ||
                  aria.includes(norm('ورودی پیام برای گپ گپ عمومی')) ||
                  ph.includes(norm('پیام گپ عمومی')) ||
                  ph.includes('chat') ||
                  ph.includes(norm('پیام'));
              if (!isChatInput) continue;
              if (inp.disabled) {
                sawDisabled = true;
              } else {
                return 'ready';
              }
            }
            return sawDisabled ? 'chat_input_disabled' : 'closed';
          }
          function isDrawerOpen() {
            var userList = document.querySelector('[data-test="userList"], [data-test="userListContent"]');
            if (isElementVisible(userList)) return true;
            var toggleBtn = document.querySelector('[data-test="toggleUserList"], [data-test="userListToggleButton"], [data-test="toggleUserListButton"]');
            if (toggleBtn && toggleBtn.getAttribute('aria-expanded') === 'true') return true;
            var allBtns = document.querySelectorAll('button[aria-label]');
            for (var tb = 0; tb < allBtns.length; tb++) {
              var lblT = norm(allBtns[tb].getAttribute('aria-label') || '');
              if (lblT.includes(norm('تغییر وضعیت نمایش کاربران و پیام‌ها')) && allBtns[tb].getAttribute('aria-expanded') === 'true') {
                return true;
              }
            }
            return false;
          }
          refreshUserCache();
          if (hasBlockingModal()) {
            return 'modal_blocking';
          }
          var inputState = getPublicChatInputState();
          if (inputState === 'ready') {
            afterOpenNotify();
            return 'already_open';
          }
          if (inputState === 'chat_input_disabled') {
            return 'chat_input_disabled';
          }

          // Step 1: Prefer explicit non-private Public Chat button (works on desktop and once mobile drawer is open)
          var chatBtnSelectors = [
            '[data-test="chatButton"]',
            '[data-test="publicChat"]',
            'button[aria-label*="Public Chat" i]',
            'button[aria-label*="گپ عمومی"]',
            'button[aria-label*="چت عمومی"]',
            'button[aria-label*="گفتگوی عمومی"]'
          ];
          for (var s = 0; s < chatBtnSelectors.length; s++) {
            var list = document.querySelectorAll(chatBtnSelectors[s]);
            for (var e = 0; e < list.length; e++) {
              var el = list[e];
              if (!isVisible(el) || isPrivateChat(el)) continue;
              var elLbl = norm((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('data-test') || ''));
              if (forbidden(elLbl) || elLbl.includes(norm('بستن')) || elLbl.includes('close')) continue;
              el.click();
              afterOpenNotify();
              return 'clicked_public_chat';
            }
          }
          var buttons = Array.from(document.querySelectorAll('button, [role="button"], div[tabindex="0"], a, li'));
          for (var i = 0; i < buttons.length; i++) {
            var b = buttons[i];
            if (!isVisible(b) || isPrivateChat(b)) continue;
            var lbl = norm((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-test') || ''));
            if (!lbl || forbidden(lbl) || lbl.includes(norm('بستن')) || lbl.includes('close')) continue;
            if (lbl.includes('public chat') || lbl.includes(norm('گپ عمومی')) || lbl.includes(norm('چت عمومی')) || lbl.includes(norm('گفتگوی عمومی')) || lbl === norm('چت') || lbl === norm('گفتگو')) {
              b.click();
              afterOpenNotify();
              return 'clicked_public_chat';
            }
          }

          // Step 2: Never toggle the sidebar closed if it is already open
          if (isDrawerOpen()) {
            return 'drawer_already_open';
          }

          // Step 3: On mobile BBB widths, open the Users / Sidebar drawer so «گپ عمومی» under «پیامها» appears
          var drawerSelectors = [
            '[data-test="toggleUserList"]',
            '[data-test="userListToggleButton"]',
            '[data-test="toggleUserListButton"]',
            'button[aria-label*="Toggle User List" i]',
            'button[aria-label*="Users" i]',
            'button[aria-label*="کاربران"]',
            'button[aria-label*="فهرست کاربران"]'
          ];
          for (var d = 0; d < drawerSelectors.length; d++) {
            var drList = document.querySelectorAll(drawerSelectors[d]);
            for (var di = 0; di < drList.length; di++) {
              var dr = drList[di];
              if (isVisible(dr)) {
                dr.click();
                afterOpenNotify();
                return 'clicked_users_drawer';
              }
            }
          }
          for (var t = 0; t < buttons.length; t++) {
            var bt = buttons[t];
            if (!isVisible(bt)) continue;
            var tLbl = norm((bt.innerText || '') + ' ' + (bt.getAttribute('aria-label') || '') + ' ' + (bt.getAttribute('data-test') || ''));
            if (forbidden(tLbl)) continue;
            if (tLbl.includes(norm('تغییر وضعیت نمایش کاربران و پیام‌ها'))) {
              bt.click();
              afterOpenNotify();
              return 'clicked_users_drawer';
            }
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Closes the BBB Public Chat sidepanel when explicitly triggered by the user's header toggle button.
     * If the public chat is open, clicks its close button ("پنهان‌سازی گپ عمومی").
     * On mobile (<= 768px), if the chat is already hidden but the users drawer is still covering the
     * slide, clicks [data-test="toggleUserList"] once to close the drawer.
     *
     * Returns 'modal_blocking', 'already_closed', 'clicked_hide_chat', 'clicked_close_drawer', or 'not_found'.
     *
     * Never clicks closeModal (audio / session details), leaveMeetingDropdown, logout, end meeting,
     * microphone, camera, hand, reactions, leave audio, or any private chat element.
     */
    val CLOSE_CHAT_PANEL_JS: String = """
        (function() {
          try {
            $NORM_TEXT_JS_FN
            $VISIBILITY_JS_FN
            $AUDIO_MODAL_JS_FN
            $PRIVATE_CHAT_JS_FN

            function labelOf(el) {
              if (!el) return '';
              var dt = el.getAttribute ? (el.getAttribute('data-test') || '') : '';
              var aria = el.getAttribute ? (el.getAttribute('aria-label') || '') : '';
              var title = el.getAttribute ? (el.getAttribute('title') || '') : '';
              var text = (el.innerText || el.textContent || '');
              return normText(dt + ' ' + aria + ' ' + title + ' ' + text);
            }
            function forbiddenClose(t) {
              return !t ||
                t.indexOf('closemodal') >= 0 || t.indexOf('audiomodal') >= 0 ||
                t.indexOf('sessiondetailsmodal') >= 0 || t.indexOf('leavemeetingdropdown') >= 0 ||
                t.indexOf('directlogoutbutton') >= 0 || t.indexOf('endmeetingbutton') >= 0 ||
                t.indexOf('microphone') >= 0 || t.indexOf('microphonebtn') >= 0 ||
                t.indexOf(normText('میکروفون')) >= 0 || t.indexOf(normText('میکروفن')) >= 0 ||
                t.indexOf('joinvideo') >= 0 || t.indexOf(normText('هم رسانی دوربین')) >= 0 ||
                t.indexOf('raisehandbtn') >= 0 || t.indexOf('reactionsbutton') >= 0 ||
                t.indexOf('leave audio') >= 0 || t.indexOf('leaveaudio') >= 0 ||
                t.indexOf('leavelistenonly') >= 0 || t.indexOf('logout') >= 0 ||
                t.indexOf(normText('خروج')) >= 0 || t.indexOf(normText('ترک کردن')) >= 0 ||
                t.indexOf('privatechat') >= 0;
            }
            function hasBlockingModal() {
              var audioModals = document.querySelectorAll('[data-test="audioModal"], [role="dialog"]');
              for (var i = 0; i < audioModals.length; i++) {
                if (isAudioModalEl(audioModals[i])) return true;
              }
              var sessionModals = document.querySelectorAll('[data-test="sessionDetailsModal"]');
              for (var j = 0; j < sessionModals.length; j++) {
                if (isElementVisible(sessionModals[j])) return true;
              }
              var closeBtns = document.querySelectorAll('button, [role="button"]');
              for (var k = 0; k < closeBtns.length; k++) {
                var btn = closeBtns[k];
                if (!isElementVisible(btn) || isInsideAudioModal(btn)) continue;
                var rawAria = (btn.getAttribute && (btn.getAttribute('aria-label') || '')) || '';
                if (normText(rawAria) === normText('بستن جزئیات جلسه')) return true;
              }
              return false;
            }
            if (hasBlockingModal()) return 'modal_blocking';

            function isPublicChatInputEl(el) {
              if (!el || isPrivateChatEl(el)) return false;
              var tag = (el.tagName || '').toLowerCase();
              var id = (el.id || '').toLowerCase();
              var dt = (el.getAttribute ? (el.getAttribute('data-test') || '') : '').toLowerCase();
              if (id === 'message-input' || dt === 'messageinput') return true;
              if (tag !== 'textarea' && tag !== 'input') return false;
              var aria = normText(el.getAttribute ? (el.getAttribute('aria-label') || '') : '');
              var ph = normText(el.getAttribute ? (el.getAttribute('placeholder') || '') : '');
              return aria.indexOf(normText('ورودی پیام برای گپ گپ عمومی')) >= 0 ||
                ph.indexOf(normText('پیام گپ عمومی')) >= 0 ||
                ph.indexOf('chat') >= 0 ||
                ph.indexOf(normText('پیام')) >= 0;
            }
            var inputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input:not([type="hidden"])');
            var isChatOpen = false;
            for (var i = 0; i < inputs.length; i++) {
              if (isPublicChatInputEl(inputs[i]) && isElementVisible(inputs[i])) { isChatOpen = true; break; }
            }

            function isDrawerOpen() {
              var panels = document.querySelectorAll('[data-test="userList"], [data-test="userListContent"]');
              for (var p = 0; p < panels.length; p++) {
                if (isElementVisible(panels[p])) return true;
              }
              var toggles = document.querySelectorAll('[data-test="toggleUserList"]');
              for (var t = 0; t < toggles.length; t++) {
                if (isElementVisible(toggles[t]) && toggles[t].getAttribute('aria-expanded') === 'true') return true;
              }
              return false;
            }
            var drawerOpen = isDrawerOpen();
            var isNarrow = (window.innerWidth || 0) <= 768;

            if (!isChatOpen && !(isNarrow && drawerOpen)) return 'already_closed';

            if (isChatOpen) {
              var hideSelectors = [
                'button[data-test="hidePublicChat"]',
                'button[data-test="closeChat"]',
                '[data-test="hidePublicChat"]',
                '[data-test="closeChat"]'
              ];
              for (var s = 0; s < hideSelectors.length; s++) {
                var list = document.querySelectorAll(hideSelectors[s]);
                for (var h = 0; h < list.length; h++) {
                  var btn = list[h];
                  if (!isElementVisible(btn) || btn.disabled) continue;
                  if (isInsideAudioModal(btn) || isPrivateChatEl(btn)) continue;
                  if (forbiddenClose(labelOf(btn))) continue;
                  btn.click();
                  try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                  return 'clicked_hide_chat';
                }
              }
              var candidates = document.querySelectorAll('button, [role="button"]');
              var hidePhrases = [
                normText('پنهان‌سازی گپ عمومی'),
                normText('بستن گپ عمومی'),
                normText('بستن چت عمومی'),
                'hide public chat',
                'close public chat'
              ];
              for (var c = 0; c < candidates.length; c++) {
                var el = candidates[c];
                if (!isElementVisible(el) || el.disabled) continue;
                if (isInsideAudioModal(el) || isPrivateChatEl(el)) continue;
                var label = labelOf(el);
                if (forbiddenClose(label)) continue;
                for (var q = 0; q < hidePhrases.length; q++) {
                  if (label.indexOf(hidePhrases[q]) >= 0) {
                    el.click();
                    try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                    return 'clicked_hide_chat';
                  }
                }
              }
            }

            if ((isChatOpen && isNarrow) || (!isChatOpen && isNarrow && drawerOpen)) {
              var toggleSelectors = [
                '[data-test="toggleUserList"]',
                '[data-test="userListToggleButton"]',
                '[data-test="toggleUserListButton"]'
              ];
              for (var ts = 0; ts < toggleSelectors.length; ts++) {
                var tList = document.querySelectorAll(toggleSelectors[ts]);
                for (var ti = 0; ti < tList.length; ti++) {
                  var tg = tList[ti];
                  if (!isElementVisible(tg) || tg.disabled) continue;
                  if (isInsideAudioModal(tg) || forbiddenClose(labelOf(tg))) continue;
                  tg.click();
                  try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                  return 'clicked_close_drawer';
                }
              }
              var allBtns = document.querySelectorAll('button, [role="button"]');
              var toggleLabel = normText('تغییر وضعیت نمایش کاربران و پیام‌ها');
              for (var ab = 0; ab < allBtns.length; ab++) {
                var abEl = allBtns[ab];
                if (!isElementVisible(abEl) || abEl.disabled) continue;
                if (isInsideAudioModal(abEl)) continue;
                var abLabel = labelOf(abEl);
                if (forbiddenClose(abLabel)) continue;
                if (abLabel.indexOf(toggleLabel) >= 0) {
                  abEl.click();
                  try { window.dispatchEvent(new Event('resize')); } catch (e) {}
                  return 'clicked_close_drawer';
                }
              }
            }

            return 'not_found';
          } catch (e) {
            return 'error:' + (e && e.message ? e.message : 'unknown');
          }
        })();
    """.trimIndent()

    /**
     * Verifies whether the public chat panel is genuinely open via input
     * («ورودی پیام برای گپ گپ عمومی» / placeholder «پیام گپ عمومی» / #message-input)
     * and excludes private chat entries and unrelated inputs such as aria="حاضر".
     */
    val CHECK_CHAT_READY_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          $PRIVATE_CHAT_JS_FN
          function isVis(el) { return isElementVisible(el); }
          var sawDisabled = false;
          var inputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input[type="text"], input:not([type="hidden"])');
          for (var i = 0; i < inputs.length; i++) {
            var inp = inputs[i];
            if (!isVis(inp) || isPrivateChatEl(inp)) continue;
            var id = (inp.id || '').toLowerCase();
            var dt = (inp.getAttribute('data-test') || '').toLowerCase();
            var aria = normText(inp.getAttribute('aria-label') || '');
            var ph = normText(inp.getAttribute('placeholder') || '');
            var isChatInput = id === 'message-input' || dt === 'messageinput' ||
                aria.includes(normText('ورودی پیام برای گپ گپ عمومی')) ||
                ph.includes(normText('پیام گپ عمومی')) ||
                ph.includes('chat') ||
                ph.includes(normText('پیام'));
            if (!isChatInput) continue;
            if (inp.disabled) {
              sawDisabled = true;
            } else {
              return 'ready';
            }
          }
          if (sawDisabled) return 'input_disabled';
          var sendBtns = document.querySelectorAll('button[data-test="sendMessageButton"], button[aria-label], button[type="submit"]');
          for (var s = 0; s < sendBtns.length; s++) {
            var sb = sendBtns[s];
            if (!isVis(sb) || sb.disabled || isPrivateChatEl(sb)) continue;
            var sLbl = normText((sb.getAttribute('aria-label') || '') + ' ' + (sb.innerText || ''));
            if (sLbl.includes(normText('ارسال پیام'))) return 'ready';
          }
          return 'waiting';
        })();
    """.trimIndent()

    /**
     * Builds a safe MutationObserver script watching ONLY the public chat container.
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
                if (aria && (aria.includes('private chat') || aria.includes('گپ خصوصی') || aria.includes('چت خصوصی') || aria.includes('گفتگوی خصوصی'))) {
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
     * dispatching a resize event, and clicking the inactive fitToWidthButton / fitToWidth /
     * «ارائه اندازهٔ متناسب با عرض صفحه» control if present.
     */
    val FIT_SLIDE_TO_SCREEN_JS: String = """
        (function() {
          $NORM_TEXT_JS_FN
          $VISIBILITY_JS_FN
          window.scrollTo(0, 0);
          try { window.dispatchEvent(new Event('resize')); } catch (e) {}
          function tryClick(btn) {
            if (!btn || btn.disabled) return null;
            if (!isElementVisible(btn)) return null;
            var pressed = (btn.getAttribute('aria-pressed') || '').toLowerCase() === 'true';
            var cls = (btn.className && typeof btn.className === 'string') ? btn.className.toLowerCase() : '';
            var lbl = normText((btn.getAttribute('aria-label') || '') + ' ' + (btn.innerText || '') + ' ' + (btn.getAttribute('title') || ''));
            var showsFitToPage = lbl.includes(normText('متناسب با صفحه')) || lbl.includes('fit to page') || lbl.includes('fit to screen');
            var isActive = pressed || cls.includes('active') || cls.includes('selected') || showsFitToPage;
            if (isActive) return 'already_active';
            btn.click();
            try { window.dispatchEvent(new Event('resize')); } catch (e) {}
            return 'clicked_fit_to_width';
          }
          var selectors = [
            'button[data-test="fitToWidthButton"]',
            '[data-test="fitToWidthButton"]',
            'button[data-test="fitToWidth"]',
            '[data-test="fitToWidth"]',
            'button[aria-label*="Fit to width" i]',
            'button[aria-label*="متناسب با عرض"]'
          ];
          for (var i = 0; i < selectors.length; i++) {
            var matched = document.querySelectorAll(selectors[i]);
            for (var m = 0; m < matched.length; m++) {
              var res = tryClick(matched[m]);
              if (res) return res;
            }
          }
          var allBtns = document.querySelectorAll('button, [role="button"]');
          for (var j = 0; j < allBtns.length; j++) {
            var b = allBtns[j];
            var lbl = normText((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || '') + ' ' + (b.getAttribute('title') || ''));
            if (lbl.includes(normText('ارائه اندازهٔ متناسب با عرض صفحه')) ||
                lbl.includes(normText('متناسب با عرض')) ||
                lbl.includes(normText('متناسب با صفحه'))) {
              var res2 = tryClick(b);
              if (res2) return res2;
            }
          }
          if ((window.innerWidth || 0) <= 768) {
            var chatInputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea[aria-label*="گپ عمومی"], input[aria-label*="گپ عمومی"]');
            for (var ci = 0; ci < chatInputs.length; ci++) {
              if (isElementVisible(chatInputs[ci])) return 'chat_covering_slide';
            }
          }
          var pres = document.querySelector('[data-test="presentationContainer"]');
          if (pres) {
            try {
              pres.dispatchEvent(new Event('pointermove', { bubbles: true }));
              pres.dispatchEvent(new Event('mousemove', { bubbles: true }));
            } catch (e) {}
          }
          return 'not_found';
        })();
    """.trimIndent()

    /**
     * Safely fills and sends a public chat message using JSONObject.quote to prevent script injection.
     * Matches exact real LMS input («ورودی پیام برای گپ گپ عمومی» / «پیام گپ عمومی») and
     * send button («ارسال پیام»), strictly excluding private chats and non-chat inputs.
     */
    fun buildSendChatMessageJs(messageText: String): String {
        val quoted = JSONObject.quote(messageText)
        return """
            (function() {
              $NORM_TEXT_JS_FN
              $VISIBILITY_JS_FN
              $PRIVATE_CHAT_JS_FN
              function isPrivateEl(el) { return isPrivateChatEl(el); }
              function firstPublic(sel) {
                var nodes = document.querySelectorAll(sel);
                for (var n = 0; n < nodes.length; n++) {
                  if (!isPrivateEl(nodes[n])) return nodes[n];
                }
                return null;
              }
              function isChatInputCandidate(el) {
                if (!el || isPrivateEl(el)) return false;
                var id = (el.id || '').toLowerCase();
                var dt = (el.getAttribute('data-test') || '').toLowerCase();
                var aria = normText(el.getAttribute('aria-label') || '');
                var ph = normText(el.getAttribute('placeholder') || '');
                return id === 'message-input' || dt === 'messageinput' ||
                    aria.includes(normText('ورودی پیام برای گپ گپ عمومی')) ||
                    ph.includes(normText('پیام گپ عمومی')) ||
                    ph.includes('chat') ||
                    ph.includes(normText('پیام'));
              }
              function findPublicInput() {
                var direct = firstPublic('#message-input, [data-test="messageInput"], textarea[aria-label*="گپ عمومی"], input[aria-label*="گپ عمومی"]');
                var visibleDisabled = null;
                var hiddenCandidate = null;
                if (direct) {
                  if (isElementVisible(direct)) {
                    if (!direct.disabled) return { el: direct, status: 'ok' };
                    visibleDisabled = direct;
                  } else {
                    hiddenCandidate = direct;
                  }
                }
                var inputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input[type="text"], input:not([type="hidden"])');
                for (var i = 0; i < inputs.length; i++) {
                  var el = inputs[i];
                  if (!isChatInputCandidate(el)) continue;
                  if (isElementVisible(el)) {
                    if (!el.disabled) return { el: el, status: 'ok' };
                    if (!visibleDisabled) visibleDisabled = el;
                  } else {
                    if (!hiddenCandidate) hiddenCandidate = el;
                  }
                }
                if (visibleDisabled) return { el: visibleDisabled, status: 'chat_input_disabled' };
                if (hiddenCandidate) return { el: hiddenCandidate, status: 'chat_input_hidden' };
                return { el: null, status: 'no_input' };
              }
              var text = $quoted;
              var found = findPublicInput();
              if (!found.el) return 'no_input';
              if (found.status !== 'ok') return found.status;
              var input = found.el;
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
              var sendCandidates = formScope.querySelectorAll('button[data-test="sendMessageButton"], button[aria-label], button[type="submit"]');
              var sendBtn = null;
              for (var j = 0; j < sendCandidates.length; j++) {
                if (!isPrivateEl(sendCandidates[j])) {
                  var sc = sendCandidates[j];
                  var sLbl = normText((sc.getAttribute('aria-label') || '') + ' ' + (sc.innerText || '') + ' ' + (sc.getAttribute('data-test') || ''));
                  if (sLbl.includes('sendmessagebutton') || sLbl.includes('send') ||
                      sLbl.includes(normText('ارسال پیام')) || sLbl.includes(normText('ارسال')) ||
                      (sc.getAttribute('type') || '').toLowerCase() === 'submit') {
                    sendBtn = sc;
                    break;
                  }
                }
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
     * Verifies whether the previously submitted message actually left the public input box
     * or appeared in the visible public chat message list.
     */
    fun buildVerifyChatMessageSentJs(messageText: String): String {
        val quoted = JSONObject.quote(messageText.trim())
        return """
            (function() {
              $NORM_TEXT_JS_FN
              $VISIBILITY_JS_FN
              $PRIVATE_CHAT_JS_FN
              function isPrivateEl(el) { return isPrivateChatEl(el); }
              var target = normText($quoted);
              var inputs = document.querySelectorAll('#message-input, [data-test="messageInput"], textarea, input[type="text"], input:not([type="hidden"])');
              var input = null;
              for (var k = 0; k < inputs.length; k++) {
                if (!isPrivateEl(inputs[k]) && isElementVisible(inputs[k])) {
                  var el = inputs[k];
                  var id = (el.id || '').toLowerCase();
                  var dt = (el.getAttribute('data-test') || '').toLowerCase();
                  var aria = normText(el.getAttribute('aria-label') || '');
                  var ph = normText(el.getAttribute('placeholder') || '');
                  if (id === 'message-input' || dt === 'messageinput' ||
                      aria.includes(normText('ورودی پیام برای گپ گپ عمومی')) ||
                      ph.includes(normText('پیام گپ عمومی')) ||
                      ph.includes('chat') ||
                      ph.includes(normText('پیام'))) {
                    input = el;
                    break;
                  }
                }
              }
              var inputVal = input ? (input.value || '').trim() : '';
              var msgs = Array.from(document.querySelectorAll('[data-test="chatUserMessageText"], [data-test="msgItem"], .chat-message, [class*="messageText"]'));
              for (var i = msgs.length - 1; i >= 0; i--) {
                if (isPrivateEl(msgs[i])) continue;
                var txt = normText(msgs[i].innerText || msgs[i].textContent || '');
                if (txt && target && txt.includes(target)) return 'verified_in_list';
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
