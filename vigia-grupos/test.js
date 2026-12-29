'use strict';
const L = require('./logica'); const a = require('assert');
const meta = { subject: 'G', announce: true, participants: [
  { id: '5517981122524@s.whatsapp.net', admin: 'superadmin' },
  { id: '99887766@lid', phoneNumber: '5511999990000@s.whatsapp.net', admin: 'admin' },
  { id: '5519988341047@s.whatsapp.net', admin: null } ] };
const msg = (part, m, extra) => Object.assign({ key: { remoteJid: '123@g.us', id: 'X', participant: part }, message: m }, extra || {});
const txt = { conversation: 'BUG DIRETO' };
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', txt), meta, []).agir, true, 'golpista');
a.equal(L.decidir(msg('5517981122524:3@s.whatsapp.net', txt), meta, []).agir, false, 'admin com device');
a.equal(L.decidir(msg('99887766@lid', txt), meta, []).agir, false, 'admin por lid');
a.equal(L.decidir(msg('5511999990000@s.whatsapp.net', txt), meta, []).agir, false, 'admin por pn');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', txt), Object.assign({}, meta, { announce: false }), []).agir, false, 'grupo aberto');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', txt), meta, ['5519988341047']).agir, false, 'meus');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', { reactionMessage: {} }), meta, []).agir, false, 'reacao');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', { senderKeyDistributionMessage: {}, messageContextInfo: {} }), meta, []).agir, false, 'chave');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', { senderKeyDistributionMessage: {}, imageMessage: { caption: 'x' } }), meta, []).agir, true, 'imagem com chave');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', { ephemeralMessage: { message: { extendedTextMessage: { text: 'oi' } } } }), meta, []).agir, true, 'efemera');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', null, { messageStubType: 27 }), meta, []).agir, false, 'stub');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', txt), null, []).agir, false, 'sem meta');
a.equal(L.decidir(Object.assign(msg('5519988341047@s.whatsapp.net', txt), { key: { remoteJid: '1@g.us', id: 'Y', participant: 'z', fromMe: true } }), meta, []).agir, false, 'fromMe');
a.equal(L.naLista(['5519988341047'], ['5519988341047@s.whatsapp.net']), true);
a.equal(L.texto(msg('x', { imageMessage: { caption: 'Cupom 96%' } })), 'Cupom 96%');
a.equal(L.decidir(msg('5519988341047@s.whatsapp.net', null, { messageStubType: 2 }), meta, []).agir, true, 'ciphertext de nao admin');
a.equal(L.decidir(msg('5517981122524@s.whatsapp.net', null, { messageStubType: 2 }), meta, []).agir, false, 'ciphertext de admin');
console.log('todos os testes passaram');
