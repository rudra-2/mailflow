import { randomBytes, randomUUID } from 'crypto';
import { Router } from 'express';
import { query } from '../services/db.js';
import { requireAuth } from '../middleware/auth.js';
import sanitizeHtml from 'sanitize-html';
import { sanitizeSignature, sanitizeComposeBody } from '../services/emailSanitizer.js';
import { redisClient } from '../services/redis.js';
import { resolveSentFolder } from '../utils/mailUtils.js';
import { createAccountSmtpTransport } from '../services/smtpTransport.js';
import { imapManager } from '../index.js';
import { getAccessibleAccount } from '../services/accountAccess.js';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function escapeHtml(str) {
  return str.replace(/&/g, '&').replace(/</g, '<').replace(/>/g, '>');
}

// Map SMTP/connection errors to user-friendly messages that don't expose server internals.
function sanitizeSmtpError(err) {
  const msg = err.message || '';
  if (/ECONNREFUSED|ENOTFOUND|ETIMEDOUT|ECONNRESET|EHOSTUNREACH/i.test(msg)) {
    return 'Could not connect to the mail server. Check your SMTP settings.';
  }
  if (/535|534|530|invalid.?login|authentication.?fail|bad.*credentials|username.*password|password.*username/i.test(msg)) {
    return 'Authentication failed. Check your email account credentials.';
  }
  if (/throttl|rate.?limit|too many|4\.2\.|4\.7\.94/i.test(msg)) {
    return 'The mail server is rate limiting sends. Please try again shortly.';
  }
  if (/550|5\.[13]\.|reject|blacklist|spam|not.?accept/i.test(msg)) {
    return 'Message was rejected by the mail server.';
  }
  if (/TLS|SSL|certificate|handshake/i.test(msg)) {
    return 'Secure connection failed. Check TLS settings.';
  }
  return 'Failed to send email. Please try again.';
}

function normalizeRecipients(input, type) {
  if (!input || input.length === 0) return [];
  const normalized = [];
  for (const item of input) {
    if (typeof item === 'string') {
      normalized.push({ email: item.trim(), name: '' });
    } else if (item && typeof item.email === 'string') {
      normalized.push({
        email: item.email.trim(),
        name: typeof item.name === 'string' ? item.name.trim() : '',
      });
    } else {
      throw { status: 400, message: `Invalid ${type} entry` };
    }
  }
  return normalized;
}

function sanitizeHeaderValue(value) {
  // Remove control characters but keep Unicode — headers support UTF-8 (RFC 6532).
  // Match ASCII control chars 0-31 and DEL (127)
  // eslint-disable-next-line no-control-regex
  return value.replace(/[\x00-\x1F\x7F]/gu, '');
}

function textToHtml(text) {
  return escapeHtml(text)
    .replace(/\n/g, '<br>')
    .replace(/ {2}/g, '&nbsp;&nbsp;');
}

function bodyToHtml(body, isHtml) {
  if (!isHtml) return textToHtml(body);
  return sanitizeComposeBody(body);
}

const router = Router();
router.use(requireAuth);


router.post('/send', async (req, res) => {
  const { accountId, aliasId, to, cc = [], bcc = [], subject, body, bodyIsHtml = false, inReplyTo, references, attachments, editedSignature, priority } = req.body;
  const VALID_PRIORITIES = new Set(['high', 'normal', 'low']);
  const emailPriority = VALID_PRIORITIES.has(priority) ? priority : 'normal';
  if (!accountId || !to?.length) return res.status(400).json({ error: 'accountId and to required' });

  // Idempotency guard. The client sends a stable X-Idempotency-Key per logical send: a
  // sequential retry after a lost success response returns the cached result, and a
  // concurrent same-key submit is blocked by the reservation set just before delivery
  // (below). Neither can produce a duplicate email.
  const idempotencyKey = typeof req.headers['x-idempotency-key'] === 'string'
    ? req.headers['x-idempotency-key'].slice(0, 128)
    : null;
  const idemKeyRedis = idempotencyKey ? `send_idem:${req.session.userId}:${idempotencyKey}` : null;
  if (idemKeyRedis) {
    const cached = await redisClient.get(idemKeyRedis).catch(() => null);
    if (cached === '__inflight__') return res.status(409).json({ error: 'This message is already being sent.' });
    if (cached) return res.json(JSON.parse(cached));
  }

  if (attachments !== undefined) {
    if (!Array.isArray(attachments)) return res.status(400).json({ error: 'attachments must be an array' });
    if (attachments.length > 100) return res.status(400).json({ error: 'Too many attachments (max 100)' });
    const totalBytes = attachments.reduce((sum, a) => sum + (typeof a.content === 'string' ? Math.ceil(a.content.length * 0.75) : 0), 0);
    if (totalBytes > 26_214_400) return res.status(400).json({ error: 'Total attachment size exceeds 25 MB' });
  }

  let normalizedTo, normalizedCc, normalizedBcc;
  try {
    normalizedTo  = normalizeRecipients(to,  'to');
    normalizedCc  = normalizeRecipients(cc,  'cc');
    normalizedBcc = normalizeRecipients(bcc, 'bcc');
  } catch (err) {
    return res.status(err.status || 400).json({ error: err.message });
  }
  const normalizedSubject = sanitizeHeaderValue(subject || '');

  // Check account access - owner, granted user, or admin
  const account = await getAccessibleAccount(accountId, req.session.userId, req.session.isAdmin);
  if (!account) return res.status(404).json({ error: 'Account not found' });

  const [, prefResult] = await Promise.all([
    Promise.resolve(account),
    query('SELECT preferences FROM users WHERE id = $1', [req.session.userId]),
  ]);
  const plaintextEmail = prefResult.rows[0]?.preferences?.plaintextEmail === true;

  // Resolve the From identity — account by default, alias if requested
  let fromName = account.sender_name || account.name;
  let fromEmail = account.email_address;
  let fromSignature = account.signature;
  let fromReplyTo = null;

  if (aliasId) {
    const aliasResult = await query(
      'SELECT * FROM account_aliases WHERE id = $1 AND account_id = $2',
      [aliasId, accountId]
    );
    if (aliasResult.rows.length) {
      const alias = aliasResult.rows[0];
      fromName = alias.name;
      fromEmail = alias.email;
      fromReplyTo = alias.reply_to || null;
      // null (DB default) means inherit from account; only override when alias has an explicit signature set
      if (alias.signature !== null) fromSignature = alias.signature;
    }
  }

  // Allow the client to override the signature per-send (editedSignature === undefined means use DB value).
  // Sanitize client-supplied HTML to prevent injecting scripts or tracking pixels into sent mail.
  const effectiveSignature = editedSignature !== undefined
    ? (editedSignature ? sanitizeSignature(editedSignature) : '')
    : (fromSignature || '');

  // Build the message
  const messageId = '<' + randomBytes(16).toString('hex') + '@' + (fromEmail.split('@')[1] || 'mailflow') + '>';
  const date = new Date().toUTCString();
  const htmlBody = bodyToHtml(body, bodyIsHtml);
  const textBody = plaintextEmail || !bodyIsHtml ? body : sanitizeHtml(body, { allowedTags: [], allowedAttributes: {} });

  // Create the transport
  let transport;
  try {
    const transportResult = await createAccountSmtpTransport(account);
    if (transportResult.error) {
      return res.status(transportResult.status || 500).json({ error: transportResult.error });
    }
    transport = transportResult.transport;
  } catch (err) {
    console.error('SMTP transport creation failed:', err);
    return res.status(500).json({ error: 'Failed to create SMTP transport' });
  }

  // Prepare email options
  const mailOptions = {
    from: `${fromName} <${fromEmail}>`,
    to: normalizedTo.map(r => `${r.name ? `"${r.name}" ` : ''}<${r.email}>`).join(', '),
    cc: normalizedCc.length ? normalizedCc.map(r => `${r.name ? `"${r.name}" ` : ''}<${r.email}>`).join(', ') : undefined,
    bcc: normalizedBcc.length ? normalizedBcc.map(r => `${r.name ? `"${r.name}" ` : ''}<${r.email}>`).join(', ') : undefined,
    subject: normalizedSubject,
    text: textBody + (effectiveSignature ? '\n\n' + effectiveSignature : ''),
    html: htmlBody + (effectiveSignature ? '<br><br>' + effectiveSignature : ''),
    messageId,
    date,
    priority: emailPriority,
    inReplyTo,
    references,
    attachments: (attachments || []).map(a => ({
      filename: a.filename || 'attachment',
      content: a.content,
      encoding: a.encoding || 'base64',
      contentType: a.contentType,
      cid: a.cid,
    })),
  };

  // Handle reply/forward headers
  if (inReplyTo) mailOptions.inReplyTo = inReplyTo;
  if (references) mailOptions.references = references;

  // Idempotency reservation — only one flight per key at a time
  if (idemKeyRedis) {
    const reserved = await redisClient.set(idemKeyRedis, '__inflight__', { EX: 300, NX: true }).catch(() => false);
    if (!reserved) return res.status(409).json({ error: 'This message is already being sent.' });
  }

  try {
    const info = await transport.sendMail(mailOptions);
    console.log('Sent email:', info.messageId, 'via account', accountId);

    // Store in Sent folder (DB + IMAP)
    const sentFolder = await resolveSentFolder(accountId, account.folder_mappings);

    // Build raw message for IMAP APPEND (similar to draft.js)
    const rawMessage = [
      `Message-ID: <${messageId}>`,
      `Date: ${new Date().toUTCString()}`,
      `From: ${fromName ? `${fromName} <${fromEmail}>` : fromEmail}`,
      `To: ${normalizedTo.map(r => r.name ? `${r.name} <${r.email}>` : r.email).join(', ')}`,
      ...(normalizedCc.length ? [`Cc: ${normalizedCc.map(r => r.name ? `${r.name} <${r.email}>` : r.email).join(', ')}`] : []),
      `Subject: ${normalizedSubject}`,
      'MIME-Version: 1.0',
      'Content-Type: multipart/alternative; boundary="MAILFLOW_BOUNDARY"',
      '',
      '--MAILFLOW_BOUNDARY',
      'Content-Type: text/plain; charset=UTF-8',
      'Content-Transfer-Encoding: 7bit',
      '',
      textBody + (effectiveSignature ? '\n\n' + effectiveSignature : ''),
      '',
      '--MAILFLOW_BOUNDARY',
      'Content-Type: text/html; charset=UTF-8',
      'Content-Transfer-Encoding: 7bit',
      '',
      htmlBody + (effectiveSignature ? '<br><br>' + effectiveSignature : ''),
      '',
      '--MAILFLOW_BOUNDARY--',
      ''
    ].join('\r\n');

    // APPEND to IMAP Sent folder first to get a valid UID
    let appendUid = null;
    try {
      const appendResult = await imapManager.appendToFolder(account, sentFolder, rawMessage, ['\\Seen']);
      appendUid = appendResult.uid;
      console.log(`Appended sent message to IMAP ${sentFolder} uid=${appendUid}`);
    } catch (appendErr) {
      console.warn('IMAP append to Sent folder failed:', appendErr.message);
      // Continue anyway - we'll still store in DB
    }

    // Build a minimal message object for the DB record (use UID from IMAP if available)
    const fullMessage = {
      id: randomUUID(),
      uid: appendUid,
      folder: sentFolder,
      message_id: messageId,
      subject: normalizedSubject,
      from_name: fromName,
      from_email: fromEmail,
      to_addresses: JSON.stringify(normalizedTo),
      cc_addresses: JSON.stringify(normalizedCc),
      bcc_addresses: JSON.stringify(normalizedBcc),
      reply_to: fromReplyTo,
      in_reply_to: inReplyTo,
      references,
      date: new Date(),
      snippet: sanitizeHtml(body, { allowedTags: [], allowedAttributes: {} }).slice(0, 200),
      is_read: true,
      is_starred: false,
      has_attachments: (attachments || []).length > 0,
      account_id: accountId,
      category: 'sent',
      list_unsubscribe: null,
      list_unsubscribe_post: null,
      unsubscribed_at: null,
      delivery_addresses: JSON.stringify([]),
    };

    // Insert into DB (note: column is 'thread_references' not 'references')
    await query(`
      INSERT INTO messages (id, uid, folder, message_id, subject, from_name, from_email, to_addresses, cc_addresses, bcc_addresses, reply_to, in_reply_to, thread_references, date, snippet, is_read, is_starred, has_attachments, account_id, category, list_unsubscribe, list_unsubscribe_post, unsubscribed_at, delivery_addresses)
      VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20,$21,$22,$23,$24)
    `, [
      fullMessage.id, fullMessage.uid, fullMessage.folder, fullMessage.message_id,
      fullMessage.subject, fullMessage.from_name, fullMessage.from_email,
      fullMessage.to_addresses, fullMessage.cc_addresses, fullMessage.bcc_addresses,
      fullMessage.reply_to, fullMessage.in_reply_to, fullMessage.references,
      fullMessage.date, fullMessage.snippet, fullMessage.is_read, fullMessage.is_starred,
      fullMessage.has_attachments, fullMessage.account_id, fullMessage.category,
      fullMessage.list_unsubscribe, fullMessage.list_unsubscribe_post,
      fullMessage.unsubscribed_at, fullMessage.delivery_addresses
    ]);

    // Also call upsertSentMessageRecord to handle threading properly
    // Fire and forget — IMAP failure shouldn't break the send response
    if (appendUid) {
      imapManager.upsertSentMessageRecord(account, sentFolder, appendUid, {
        messageId: fullMessage.message_id,
        subject: fullMessage.subject,
        fromName: fullMessage.from_name,
        fromEmail: fullMessage.from_email,
        to: normalizedTo.map(r => r.email),
        cc: normalizedCc.map(r => r.email),
        snippet: fullMessage.snippet,
        date: fullMessage.date,
        inReplyTo: fullMessage.in_reply_to,
        references: fullMessage.references,
      }).catch(err => console.warn('IMAP upsertSentMessageRecord failed:', err.message));
    }

    // Broadcast the new sent message to all connected clients for this account
    imapManager.broadcast({ type: 'message_added', accountId, message: fullMessage }, account.user_id);

    // Track contacts for auto-complete
    for (const r of [...normalizedTo, ...normalizedCc, ...normalizedBcc]) {
      if (!r.email) continue;
      const abResult = await query(
        `INSERT INTO address_books (user_id, name) VALUES ($1, 'Personal')
         ON CONFLICT (user_id, name) DO UPDATE SET updated_at = NOW()
         RETURNING id`,
        [req.session.userId]
      );
      const addressBookId = abResult.rows[0].id;

      const email = r.email.toLowerCase();
      const displayName = r.name || r.email;
      const emailsJson = JSON.stringify([{ value: email, type: 'other', primary: true }]);

      // Upsert by (address_book_id, primary_email) — bump send_count and promote from is_auto.
      await query(`
        INSERT INTO contacts (address_book_id, user_id, uid, display_name, primary_email, emails, is_auto, send_count, last_sent)
        VALUES ($1, $2, gen_random_uuid()::text, $3::text, $4::text, $5::jsonb, false::boolean, 1::int, NOW())
        ON CONFLICT (address_book_id, primary_email)
        DO UPDATE SET
          display_name = COALESCE(EXCLUDED.display_name, contacts.display_name),
          send_count = contacts.send_count + 1,
          is_auto = false,
          last_sent = NOW()
      `, [addressBookId, req.session.userId, displayName, email, emailsJson]);
    }

    const result = { ok: true, messageId: info.messageId, message: fullMessage };
    if (idemKeyRedis) {
      await redisClient.set(idemKeyRedis, JSON.stringify(result), { EX: 3600 }).catch(() => {});
    }
    res.json(result);
  } catch (err) {
    console.error('Send error:', err);
    if (idemKeyRedis) {
      await redisClient.del(idemKeyRedis).catch(() => {});
    }
    res.status(500).json({ error: sanitizeSmtpError(err) });
  } finally {
    try { transport.close(); } catch { /* ignore */ }
  }
});


// Reply/forward compose: load original message + account
router.get('/compose/:id', async (req, res) => {
  const { id } = req.params;
  if (!UUID_RE.test(id)) return res.status(400).json({ error: 'Invalid message id' });

  const result = await query(`
    SELECT m.*, a.user_id FROM messages m
    JOIN email_accounts a ON m.account_id = a.id
    WHERE m.id = $1
      AND (a.user_id = $2
           OR EXISTS (SELECT 1 FROM email_account_users eau
                      WHERE eau.email_account_id = a.id AND eau.user_id = $2)
           OR $3)
  `, [id, req.session.userId, req.session.isAdmin]);

  if (!result.rows.length) return res.status(404).json({ error: 'Message not found' });
  const message = result.rows[0];

  // Verify access to the account using the shared helper
  const account = await getAccessibleAccount(message.account_id, req.session.userId, req.session.isAdmin);
  if (!account) return res.status(404).json({ error: 'Account not found' });

  res.json({ message, account });
});


// Validate account exists and user has access (for compose form)
router.get('/accounts/:id', async (req, res) => {
  const { id } = req.params;
  if (!UUID_RE.test(id)) return res.status(400).json({ error: 'Invalid account id' });

  const account = await getAccessibleAccount(id, req.session.userId, req.session.isAdmin);
  if (!account) return res.status(404).json({ error: 'Account not found' });

  // Return minimal account info needed for compose
  res.json({
    id: account.id,
    name: account.name,
    email_address: account.email_address,
    sender_name: account.sender_name,
    signature: account.signature,
    folder_mappings: account.folder_mappings,
    aliases: account.aliases || [],
  });
});


export default router;