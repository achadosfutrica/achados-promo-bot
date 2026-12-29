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

// tipos que nao sao postagem (sistema, reacao, enquete, etc.)
const IGNORAR = new Set(['protocolMessage', 'senderKeyDistributionMessage', 'reactionMessage', 'pollUpdateMessage',
  'messageContextInfo', 'keepInChatMessage', 'pinInChatMessage', 'encReactionMessage', 'encEventResponseMessage',
  // 29/12: avisos tecnicos do proprio WhatsApp (nunca sao postagem de alguem)
  'fastRatchetKeySenderKeyDistributionMessage', 'stickerSyncRmrMessage', 'placeholderMessage', 'messageHistoryBundle', 'messageHistoryNotice', 'callLogMesssage']);

function conteudo(m) {
  if (!m) return null;
  for (const w of ['ephemeralMessage', 'viewOnceMessage', 'viewOnceMessageV2', 'viewOnceMessageV2Extension', 'documentWithCaptionMessage', 'editedMessage']) {
    if (m[w] && m[w].message) return conteudo(m[w].message);
  }
  return m;
}

// 29/12: mensagem que o vigia nao conseguiu abrir (CIPHERTEXT = stub 2) tambem conta: num grupo so de admins,
// qualquer coisa enviada por quem nao e admin ja e o golpe, mesmo sem dar para ler o conteudo.
function temConteudo(msg) {
  const c = conteudo(msg && msg.message);
  return Object.keys(c || {}).some(t => !IGNORAR.has(t) && c[t] !== null && c[t] !== undefined);
}
// 29/12: "fechada" = nao abriu. Inclui a que abriu so a chave do grupo e nao o texto (1a mensagem de quem acabou de entrar).
function fechada(msg) { return !!msg && msg.messageStubType === 2 && !temConteudo(msg); }
function ePostagem(msg) {
  if (!msg) return false;
  if (fechada(msg)) return true;
  if (msg.messageStubType && msg.messageStubType !== 2) return false;
  return temConteudo(msg);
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
  return { agir: true, remetente: rem, motivo: 'nao admin postou em grupo so de admins' };
}

// lista negra: array de ids (so digitos/base)
function naLista(lista, ids) { const s = new Set(lista); return ids.map(base).some(i => s.has(i)); }

module.exports = { num, base, idsDoParticipante, idsDoRemetente, ePostagem, temConteudo, fechada, texto, decidir, naLista };
