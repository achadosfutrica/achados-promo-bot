// Regras puras (sem WhatsApp) — testadas em test.js
'use strict';

function num(s) { return String(s || '').replace(/\D/g, ''); }

// "5517...@s.whatsapp.net", "123@lid", "5517...:12@s.whatsapp.net" -> "5517..." / "123"
function base(jid) { return String(jid || '').split('@')[0].split(':')[0]; }

// todos os ids pelos quais um participante do grupo pode aparecer
function idsDoParticipante(p) {
  return [p.id, p.jid, p.lid, p.phoneNumber].filter(Boolean).map(base);
}

// ids do remetente de uma mensagem de grupo
function idsDoRemetente(msg) {
  const k = msg.key || {};
  return [k.participant, k.participantPn, k.participantAlt, k.participantLid, msg.participant].filter(Boolean).map(base);
}

// 29/12 (pedido do dono): membro SO pode ser removido por POSTAGEM de verdade, das que aparecem no grupo.
// Lista fechada: o que nao esta aqui nunca remove ninguem.
const POSTAGEM = new Set(['conversation', 'extendedTextMessage', 'imageMessage', 'videoMessage', 'ptvMessage', 'audioMessage',
  'documentMessage', 'stickerMessage', 'stickerPackMessage', 'contactMessage', 'contactsArrayMessage', 'locationMessage',
  'liveLocationMessage', 'groupInviteMessage', 'newsletterAdminInviteMessage', 'productMessage', 'orderMessage', 'invoiceMessage',
  'templateMessage', 'highlyStructuredMessage', 'buttonsMessage', 'listMessage', 'interactiveMessage', 'richResponseMessage',
  'pollCreationMessage', 'pollCreationMessageV2', 'pollCreationMessageV3', 'eventMessage', 'albumMessage',
  'sendPaymentMessage', 'requestPaymentMessage', 'paymentInviteMessage', 'scheduledCallCreationMessage']);
// Atitudes comuns de membro e avisos tecnicos do WhatsApp: ignora em silencio.
const IGNORAR = new Set(['protocolMessage', 'senderKeyDistributionMessage', 'reactionMessage', 'pollUpdateMessage',
  'messageContextInfo', 'keepInChatMessage', 'pinInChatMessage', 'encReactionMessage', 'encEventResponseMessage',
  'fastRatchetKeySenderKeyDistributionMessage', 'stickerSyncRmrMessage', 'placeholderMessage', 'messageHistoryBundle', 'messageHistoryNotice', 'callLogMesssage',
  'call', 'bcallMessage', 'chat', 'scheduledCallEditMessage', 'requestPhoneNumberMessage', 'limitSharingMessage',
  'templateButtonReplyMessage', 'buttonsResponseMessage', 'listResponseMessage', 'interactiveResponseMessage',
  'declinePaymentRequestMessage', 'cancelPaymentRequestMessage', 'pollResultSnapshotMessage', 'secretEncryptedMessage',
  'statusMentionMessage', 'groupStatusMentionMessage', 'statusNotificationMessage', 'statusAddYours', 'botTaskMessage']);
// "envelopes": o que vale e a mensagem de dentro
const EMBRULHO = ['ephemeralMessage', 'viewOnceMessage', 'viewOnceMessageV2', 'viewOnceMessageV2Extension', 'documentWithCaptionMessage',
  'editedMessage', 'deviceSentMessage', 'groupMentionedMessage', 'associatedChildMessage', 'lottieStickerMessage', 'botInvokeMessage',
  'pollCreationMessageV4', 'pollCreationMessageV5', 'pollCreationOptionImageMessage', 'eventCoverImage'];

function conteudo(m) {
  if (!m) return null;
  for (const w of EMBRULHO) {
    if (m[w] && m[w].message) return conteudo(m[w].message);
  }
  return m;
}

const cheio = (t, v) => v !== null && v !== undefined && !(t === 'conversation' && !String(v).trim());
// Conteudos que um golpista pode usar para mostrar texto sem ser uma postagem comum. SO AVISAM, nunca removem.
const SO_AVISA = new Set(['templateButtonReplyMessage', 'buttonsResponseMessage', 'listResponseMessage', 'interactiveResponseMessage',
  'groupStatusMentionMessage']);
const eEdicao = (t, v) => (t === 'protocolMessage' && !!v && !!v.editedMessage) ||
  (t === 'secretEncryptedMessage' && !!v && (v.secretEncType === 2 || v.secretEncType === 'MESSAGE_EDIT'));
// olha TODAS as camadas (um envelope com reacao dentro nao pode esconder um texto do lado de fora)
function camadas(m, prof) {
  if (!m) return [];
  const r = [];
  for (const t of Object.keys(m)) {
    if (!cheio(t, m[t])) continue;
    if (EMBRULHO.includes(t) && m[t].message && prof < 12) r.push(...camadas(m[t].message, prof + 1));
    else r.push([t, m[t]]);
  }
  return r;
}
// 'postagem' | 'duvida' (so avisa) | 'nada' (reacao, voto, aviso tecnico, vazio)
function classe(msg) {
  const cs = camadas(msg && msg.message, 0);
  if (cs.some(([t]) => POSTAGEM.has(t))) return 'postagem';
  return cs.some(([t, v]) => SO_AVISA.has(t) || eEdicao(t, v) || !IGNORAR.has(t)) ? 'duvida' : 'nada';
}
// "fechada" = nao abriu (CIPHERTEXT = stub 2). Inclui a que abriu so a chave do grupo e nao o texto. Nunca remove ninguem.
function fechada(msg) { return !!msg && msg.messageStubType === 2 && classe(msg) === 'nada'; }
function ePostagem(msg) {
  if (!msg) return false;
  if (fechada(msg)) return true;
  if (msg.messageStubType && msg.messageStubType !== 2) return false; // entrou, saiu, trocou de numero etc.
  return classe(msg) !== 'nada';
}

function texto(msg) {
  if (!msg.message || fechada(msg)) return '(mensagem que o WhatsApp nao deixou abrir)';
  const c = conteudo(msg.message) || {};
  return String(c.conversation || (c.extendedTextMessage && c.extendedTextMessage.text) ||
    (c.imageMessage && c.imageMessage.caption) || (c.videoMessage && c.videoMessage.caption) ||
    (c.documentMessage && c.documentMessage.caption) || Object.keys(c).join(',')).slice(0, 300);
}

// Decide se a mensagem e golpe: grupo "somente admins" + remetente que nao e admin nem um dos meus numeros.
// meta = groupMetadata do grupo (visto pelo numero admin). meus = lista de numeros so com digitos.
function decidir(msg, meta, meus) {
  const jid = msg.key && msg.key.remoteJid;
  if (!jid || !jid.endsWith('@g.us')) return { agir: false, motivo: 'nao e grupo' };
  if (msg.key.fromMe) return { agir: false, motivo: 'minha' };
  if (!ePostagem(msg)) return { agir: false, motivo: 'nao e postagem' };
  if (!meta) return { agir: false, motivo: 'grupo nao monitorado' };
  if (!meta.announce) return { agir: false, motivo: 'grupo aberto (todos podem enviar)' };
  const rem = idsDoRemetente(msg);
  if (!rem.length) return { agir: false, motivo: 'sem remetente' };
  const meusSet = new Set((meus || []).map(num));
  if (rem.some(r => meusSet.has(r))) return { agir: false, motivo: 'um dos meus numeros' };
  const admins = new Set();
  (meta.participants || []).forEach(p => { if (p.admin) idsDoParticipante(p).forEach(i => admins.add(i)); });
  if (rem.some(r => admins.has(r))) return { agir: false, motivo: 'admin do grupo' };
  if (!fechada(msg) && classe(msg) === 'duvida') return { agir: false, duvida: true, remetente: rem, motivo: 'tipo desconhecido' };
  return { agir: true, remetente: rem, motivo: 'nao admin postou em grupo so de admins' };
}

// lista negra: array de ids (so digitos/base)
function naLista(lista, ids) { const s = new Set(lista); return ids.map(base).some(i => s.has(i)); }

module.exports = { num, base, idsDoParticipante, idsDoRemetente, ePostagem, classe, fechada, POSTAGEM, IGNORAR, EMBRULHO, texto, decidir, naLista };
