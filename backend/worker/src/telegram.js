/**
 * BridgeNotiBank — Telegram Routing & Formatting Integration.
 * Ticket 16: Deterministic routing fallback (Group + Topic -> Group -> User ID)
 * and formula-injection-safe data sanitization.
 */

export function sanitizeCsvCell(value) {
  if (value === null || value === undefined) return "";
  const str = String(value);
  // CSV formula injection protection: escape leading formula trigger characters
  if (/^[\=\+\-\@\t\r]/.test(str)) {
    return `'${str}`;
  }
  return str;
}

export function formatCreditAmount(amountMinor, currency = "VND", scale = 0) {
  const digits = String(amountMinor || 0).trim();
  if (scale <= 0) {
    return `+${Number(digits).toLocaleString("en-US")} ${currency}`;
  }
  const whole = digits.slice(0, -scale) || "0";
  const frac = digits.slice(-scale).padStart(scale, "0");
  return `+${Number(whole).toLocaleString("en-US")}.${frac} ${currency}`;
}

export function formatEventTelegramMessage(event) {
  const amountStr = formatCreditAmount(event.amountMinor, event.currency, event.scale);
  const memoStr = event.memo ? `\n📝 *Nội dung:* ${escapeMarkdown(event.memo)}` : "";
  const timeStr = event.observedAt
    ? new Date(event.observedAt).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" })
    : "Vừa xong";

  const safeAccount = String(event.accountMasked || "N/A").replace(/`/g, "'");
  return `💰 *TIỀN VỀ TÀI KHOẢN*
🏦 *Ngân hàng:* ${escapeMarkdown(event.bankLabel || "N/A")}
💵 *Số tiền:* *${amountStr}*
💳 *Tài khoản:* \`${safeAccount}\`${memoStr}
🔢 *Thứ tự đồng bộ:* #${event.serverSequence}
⏰ *Thời gian:* ${timeStr}`;
}

function escapeMarkdown(text) {
  if (!text) return "";
  return String(text).replace(/([_*\[\]()~`>#+-=|{}.!])/g, "\\$1");
}

/**
 * Deterministically routes a message along the fallback chain:
 * 1. (groupId + topicId)
 * 2. (groupId) main thread
 * 3. (targetUserId) direct message
 */
export async function sendTelegramWithFallback({
  botToken,
  targetUserId,
  groupId = null,
  topicId = null,
  text,
  fetchFn = fetch
}) {
  if (!botToken || !targetUserId) {
    return { ok: false, error: "Missing botToken or targetUserId" };
  }

  const endpoint = `https://api.telegram.org/bot${botToken}/sendMessage`;

  // Step 1: Try (groupId + topicId) if both exist
  if (groupId && topicId) {
    try {
      const res = await fetchFn(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          chat_id: groupId,
          message_thread_id: Number(topicId),
          text,
          parse_mode: "Markdown"
        })
      });
      if (res.ok) {
        return { ok: true, channel: "topic", chatId: groupId, topicId };
      }
    } catch {
      // Fall through to groupId main thread
    }
  }

  // Step 2: Try groupId main chat if groupId exists
  if (groupId) {
    try {
      const res = await fetchFn(endpoint, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          chat_id: groupId,
          text,
          parse_mode: "Markdown"
        })
      });
      if (res.ok) {
        return { ok: true, channel: "group", chatId: groupId };
      }
    } catch {
      // Fall through to targetUserId DM
    }
  }

  // Step 3: Mandatory fallback to targetUserId DM
  try {
    const res = await fetchFn(endpoint, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        chat_id: targetUserId,
        text,
        parse_mode: "Markdown"
      })
    });
    if (res.ok) {
      return { ok: true, channel: "user_dm", chatId: targetUserId };
    }
    return { ok: false, error: `Telegram DM failed with HTTP ${res.status}` };
  } catch (err) {
    return { ok: false, error: String(err?.message || err) };
  }
}
