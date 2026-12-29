// Vigia dos grupos — Achados Futrica
// Dois aparelhos conectados:
//  • VIGIA (chip reserva, membro comum): enxerga as mensagens de golpe que o WhatsApp esconde dos admins.
//  • ADMIN (seu numero admin, como "aparelho conectado"): apaga a mensagem, remove e bloqueia o numero.
// Configuracao (variaveis no Railway): VIGIA_NUMERO, ADMIN_NUMERO, MEUS_NUMEROS, TG_TOKEN, TG_CHAT, MODO (ativo|teste)
'use strict';
const fs = require('fs');
const path = require('path');
const http = require('http');
const P = require('pino');
const B = require('@whiskeysockets/baileys');
const L = require('./logica');

const makeWASocket = B.default || B.makeWASocket;
const { useMultiFileAuthState, DisconnectReason, fetchLatestBaileysVersion, Browsers } = B;

const DATA = process.env.DATA_DIR || '/data';
const CFG = {
  vigia: L.num(process.env.VIGIA_NUMERO),
  admin: L.num(process.env.ADMIN_NUMERO),
  meus: String(process.env.MEUS_NUMEROS || '').split(/[,;\s]+/).map(L.num).filter(Boolean),
  modo: String(process.env.MODO || 'ativo').toLowerCase(),
  tg: process.env.TG_TOKEN || '',
  tgChat: process.env.TG_CHAT || ''
};
CFG.meus.push(CFG.admin, CFG.vigia);
// 29/12: outros numeros do Oscar e ids internos (lid) ja conhecidos
CFG.meus.push('551731550050', '10304499011598', '13499937894476', '209856967528690');

const log = P({ level: process.env.LOG_LEVEL || 'info' });
const silencio = P({ level: 'silent' });
fs.mkdirSync(DATA, { recursive: true });

// ---------- lista negra (fica no volume /data) ----------
const LISTA = path.join(DATA, 'lista_negra.json');
let lista = [];
try { lista = JSON.parse(fs.readFileSync(LISTA, 'utf8')); } catch (e) { lista = []; }
// 29/12: golpistas do PlayStation (Eletro 28/12 e G 29/12)
['5516982147552', '5512981623289', '573011373892'].forEach(i => { if (!lista.includes(i)) lista.push(i); });
function addLista(ids) {
  let mudou = false;
  ids.map(L.base).filter(Boolean).forEach(i => { if (!lista.includes(i)) { lista.push(i); mudou = true; } });
  if (mudou) fs.writeFileSync(LISTA, JSON.stringify(lista, null, 1));
}

// ---------- Telegram ----------
async function avisar(txt) {
  log.info({ aviso: txt });
  if (!CFG.tg || !CFG.tgChat) return;
  try {
    await fetch('https://api.telegram.org/bot' + CFG.tg + '/sendMessage', {
      method: 'POST', headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ chat_id: CFG.tgChat, text: txt, disable_web_page_preview: true })
    });
  } catch (e) { log.warn({ err: String(e) }, 'telegram falhou'); }
}

async function avisarFoto(buf, legenda) {
  if (!CFG.tg || !CFG.tgChat) { log.info(legenda); return; }
  try {
    const fd = new FormData();
    fd.append('chat_id', CFG.tgChat); fd.append('caption', legenda);
    fd.append('photo', new Blob([buf], { type: 'image/png' }), 'qr.png');
    const r = await fetch('https://api.telegram.org/bot' + CFG.tg + '/sendPhoto', { method: 'POST', body: fd });
    log.info('telegram foto: status ' + r.status); // 29/12: registra se o Telegram aceitou a foto
  } catch (e) { log.warn({ err: String(e) }, 'telegram foto falhou'); }
}

// ---------- conexoes ----------
const S = { vigia: null, admin: null };
const estado = { vigia: 'iniciando', admin: 'iniciando', golpes: 0, inicio: new Date().toISOString(), ultimo: null };

const ultimoCodigo = {};
const qrEnviado = {};
async function conectar(nome, numero) {
  let pasta = path.join(DATA, 'sessao_' + nome + (nome === 'vigia' ? (numero === '551731550051' ? '_v2' : '_' + numero) : ''));
  // 29/12: no modo QR usa uma sessao nova e limpa (a antiga ficou presa nas tentativas de codigo). A antiga nao e apagada.
  if (nome === 'vigia' && String(process.env.VIGIA_QR || '0') === '1') pasta += '_qr';  // 29/12: cada chip vigia tem a sua sessao
  const { state, saveCreds } = await useMultiFileAuthState(pasta);
  let version;
  try { version = (await fetchLatestBaileysVersion()).version; } catch (e) { version = undefined; }
  const sock = makeWASocket({
    version, auth: state, logger: silencio,
    browser: Browsers.macOS('Chrome'),
    markOnlineOnConnect: false, syncFullHistory: false, generateHighQualityLinkPreview: false,
    shouldSyncHistoryMessage: () => false
  });
  S[nome] = sock;
  sock.ev.on('creds.update', saveCreds);

  const usarQR = nome === 'vigia' && String(process.env.VIGIA_QR || '0') === '1';
  if (!state.creds.registered && usarQR) {
    sock.ev.on('connection.update', async (u) => {
      // 29/12: QR enviado UMA unica vez por execucao (pedido do dono)
      if (!u.qr || qrEnviado[nome]) return;
      log.info(nome + ': QR recebido do WhatsApp, enviando ao Telegram');
      qrEnviado[nome] = true;
      estado[nome] = 'aguardando QR';
      await avisarFoto(await require('qrcode').toBuffer(u.qr, { width: 600, margin: 2 }),
        '📷 Vigia — conectar o chip VIGIA pelo QR:\nNo celular do chip: WhatsApp > ⋮ > Aparelhos conectados > Conectar aparelho e aponte a câmera para este QR (abra o Telegram no computador). Vale cerca de 1 minuto. Este QR e enviado UMA vez so.');
    });
  }
  if (!state.creds.registered && !usarQR) {
    if (!numero) { await avisar('⚠️ Vigia: falta o numero de ' + nome.toUpperCase() + ' nas variaveis.'); return; }
    setTimeout(async () => {
      try {
        // 29/12: no maximo 1 codigo a cada 3 min (antes, cada queda gerava um codigo novo e invalidava o anterior)
        if (Date.now() - (ultimoCodigo[nome] || 0) < 180000) { log.info('codigo recente ainda valido, nao peco outro'); return; }
        if (S[nome] !== sock) return;
        ultimoCodigo[nome] = Date.now();
        const cod = await sock.requestPairingCode(numero);
        estado[nome] = 'aguardando codigo ' + cod;
        await avisar('🔗 Vigia — conectar o numero ' + nome.toUpperCase() + ' (+' + numero + '):\n\n' +
          'No celular desse numero: WhatsApp > ⋮ > Aparelhos conectados > Conectar aparelho > "Conectar com numero de telefone" e digite:\n\n' + cod +
          '\n\n(o codigo vale poucos minutos; se expirar, eu mando outro)');
      } catch (e) { log.warn({ err: String(e) }, 'codigo de pareamento falhou'); }
    }, 4000);
    // se ninguem digitar o codigo em 5 min, gera outro
    setTimeout(() => { if (!state.creds.registered && S[nome] === sock) { try { sock.end(new Error('codigo expirou')); } catch (e) {} } }, 300000);
  }

  sock.ev.on('connection.update', async (u) => {
    if (u.connection === 'open') {
      estado[nome] = 'conectado';
      // 29/12: o proprio numero tambem aparece por um id "lid" (ex.: 10304499011598@lid). Conta como meu.
      try {
        const meusIds = [sock.user && sock.user.id, sock.user && sock.user.lid].filter(Boolean).map(L.base);
        log.info(nome + ' conectado com os ids ' + meusIds.join(' / ')); // 29/12: so no log (era aviso no Telegram)
        meusIds.forEach(i => { if (!CFG.meus.includes(i)) CFG.meus.push(i); });
        const antes = lista.length;
        lista = lista.filter(i => !CFG.meus.includes(i));
        if (lista.length !== antes) { fs.writeFileSync(LISTA, JSON.stringify(lista, null, 1)); }
        setTimeout(async () => { // desfaz bloqueios errados entre os meus numeros
          for (const s2 of [S.admin, S.vigia]) for (const i of CFG.meus) { if (!s2) continue;
            for (const suf of ['@s.whatsapp.net', '@lid']) { try { await s2.updateBlockStatus(i + suf, 'unblock'); } catch (e) {} } }
        }, 20000);
      } catch (e) { log.warn({ err: String(e) }, 'ids proprios'); }
      log.info(nome + ' conectado');
      if (nome === 'admin') setTimeout(varrerLista, 15000);
    }
    if (u.connection === 'close') {
      const cod = u.lastDisconnect && u.lastDisconnect.error && u.lastDisconnect.error.output && u.lastDisconnect.error.output.statusCode;
      estado[nome] = 'desconectado (' + cod + ')';
      log.info(nome + ' desconectou, motivo ' + cod); // 29/12: registra o motivo da queda
      if (S[nome] !== sock) return; // conexao antiga, ja substituida
      if (!state.creds.registered) {
        // ainda nao conectado: reconecta com a mesma chave e pede um codigo novo (sem apagar nada)
        setTimeout(() => conectar(nome, numero).catch(e => log.error(e)), 15000);
        return;
      }
      if (cod === DisconnectReason.loggedOut) {
        await avisar('❌ Vigia: o numero ' + nome.toUpperCase() + ' foi desconectado do WhatsApp. Vou pedir um novo codigo.');
        try { fs.rmSync(pasta, { recursive: true, force: true }); } catch (e) {}
      }
      setTimeout(() => conectar(nome, numero).catch(e => log.error(e)), cod === DisconnectReason.loggedOut ? 5000 : 3000);
      setTimeout(() => { if (estado[nome] !== 'conectado') avisar('⚠️ Vigia: o numero ' + nome.toUpperCase() + ' esta sem conexao ha 3 min (' + estado[nome] + ').'); }, 180000);
    }
  });

  if (nome === 'vigia') sock.ev.on('messages.upsert', ({ messages, type }) => messages.forEach(m => {
    // 29/12: registra no log TODA mensagem de grupo que o vigia recebe (para saber se o golpe chega ate ele)
    try { const k = m.key || {}; if ((k.remoteJid || '').endsWith('@g.us')) log.info({ rec: 1, g: k.remoteJid, de: k.participant, alt: k.participantAlt || k.participantPn, tipo: m.message ? Object.keys(m.message).join(',') : ('stub' + m.messageStubType), up: type }, 'msg grupo'); } catch (e) {}
    tratar(m).catch(e => log.error(e));
  }));
  if (nome === 'admin') sock.ev.on('group-participants.update', (ev) => entrou(ev).catch(e => log.error(e)));
  if (nome === 'vigia') sock.ev.on('group-participants.update', (ev) => { if (ev.action === 'add') registrarEntrada((ev.participants || []).flatMap(x => typeof x === 'string' ? [x] : [x.id, x.phoneNumber, x.lid]).filter(Boolean)); });
}

// metadados do grupo vistos pelo ADMIN (com cache de 10 min)
const metaCache = new Map();
async function meta(jid, forcar) {
  const c = metaCache.get(jid);
  if (!forcar && c && Date.now() - c.t < 600000) return c.m;
  if (!S.admin || estado.admin !== 'conectado') return c ? c.m : null;
  try { const m = await S.admin.groupMetadata(jid); metaCache.set(jid, { t: Date.now(), m }); return m; }
  catch (e) { return null; } // admin nao esta nesse grupo
}

function souAdmin(m) {
  return !!(m && (m.participants || []).some(p => p.admin && L.idsDoParticipante(p).includes(CFG.admin)));
}

function participanteNoGrupo(m, ids) {
  return (m.participants || []).find(p => L.idsDoParticipante(p).some(i => ids.includes(i)));
}

const vistos = new Set();
const DIAG = path.join(DATA, 'avisos_fechadas.json');
const diag = new Map((() => { try { return Object.entries(JSON.parse(fs.readFileSync(DIAG, 'utf8'))); } catch (e) { return []; } })());
function salvarDiag() { try { const o = {}; const lim = Date.now() - 2 * 86400000; diag.forEach((v, k) => { if (v > lim) o[k] = v; }); fs.writeFileSync(DIAG, JSON.stringify(o)); } catch (e) {} }
const cifradas = new Map();
async function tratarFechada(msg) { msg._fechada = true; vistos.add(msg.key.id); return tratarCore(msg); }
async function tratar(msg) {
  const id = msg.key && msg.key.id;
  if (!id || vistos.has(id)) return;
  const jid = msg.key.remoteJid || '';
  if (!jid.endsWith('@g.us')) return;
  // 29/12: mensagem que ainda nao abriu (reacao de membro, chave atrasada...) NAO entra em 'vistos':
  // o WhatsApp costuma mandar de novo ja aberta. So avisa se em 90 s ela continuar fechada.
  if (!msg.message && msg.messageStubType === 2) {
    if (entrouHaPouco(L.idsDoRemetente(msg))) { vistos.add(id); msg._recente = true; return tratarCore(msg); }
    if (cifradas.has(id)) return;
    cifradas.set(id, Date.now());
    setTimeout(() => { if (!vistos.has(id)) tratarFechada(msg).catch(e => log.error(e)); cifradas.delete(id); }, 90000);
    return;
  }
  vistos.add(id); if (vistos.size > 5000) vistos.clear();
  return tratarCore(msg);
}

async function tratarCore(msg) {
  const id = msg.key.id, jid = msg.key.remoteJid;
  let m = await meta(jid);
  if (!m && S.vigia) { try { m = await S.vigia.groupMetadata(jid); } catch (e) {} } // admin fora do grupo: usa a visao do vigia
  let d = L.decidir(msg, m, CFG.meus);
  if (d.agir) { const f = await meta(jid, true); if (f) m = f; d = L.decidir(msg, m, CFG.meus); } // confirma com dados frescos
  if (!d.agir) {
    // diagnostico: avisa (no maximo 1x a cada 15 min por motivo) quando ignora algo suspeito
    const rem = L.idsDoRemetente(msg);
    const meu = rem.some(r => CFG.meus.includes(r));
    if (!meu && !msg.key.fromMe && ['grupo nao monitorado', 'sem remetente'].includes(d.motivo)) {
      const k = d.motivo + jid;
      if (Date.now() - (diag.get(k) || 0) > 15 * 60000) { diag.set(k, Date.now());
        await avisar('🔎 Vigia (diagnostico): ignorei uma mensagem em ' + ((m && m.subject) || jid) + ' de +' + (rem[0] || '?') + ' — motivo: ' + d.motivo + '. Me mande este aviso.'); }
    }
    return;
  }

  estado.golpes++; estado.ultimo = new Date().toISOString();
  const quem = d.remetente[0];
  const res = [];
  const p = participanteNoGrupo(m, d.remetente);
  const alvo = (p && p.id) || msg.key.participant;

  if (p && p.admin) return; // seguranca: nunca age contra um admin
  if ((p && L.idsDoParticipante(p).some(i => CFG.meus.includes(i))) || d.remetente.some(i => CFG.meus.includes(i))) return; // nunca contra os meus
  if (!msg.message && !msg._recente) {
    // 29/12: mensagem que nao abre -> SO avisa (o robo confundiu o proprio chip vigia com golpista)
    const k = 'cifra' + quem;   // 29/12: no maximo 1 aviso por numero a cada 24 h
    if (Date.now() - (diag.get(k) || 0) > 24 * 3600000) { diag.set(k, Date.now()); salvarDiag();
      await avisar('🔎 Possivel golpe em ' + ((m && m.subject) || jid) + ' de +' + quem + ' (mensagem que o WhatsApp nao deixou abrir). NAO agi: confira no grupo.\n[ids: ' + d.remetente.join(',') + ' | membro: ' + (p ? L.idsDoParticipante(p).join(',') + (p.admin ? ' admin' : ' comum') : 'nao achado') + ']'); }
    estado.golpes--; return;
  }
  if (!p) {
    // nao achei o remetente na lista de membros (pode ser formato de id diferente): so aviso, nao removo ninguem
    await avisar('🚨 Possivel golpe em ' + ((m && m.subject) || jid) + ' de +' + quem + ', mas nao achei esse numero na lista de membros, entao NAO agi. Mensagem: ' + L.texto(msg));
    return;
  }
  if (CFG.modo === 'ativo' && souAdmin(m)) {
    const chave = { remoteJid: jid, fromMe: false, id, participant: msg.key.participant };
    // o VIGIA recebeu a mensagem: vira admin por instantes, apaga e volta a ser membro comum
    const pv = participanteNoGrupo(m, [CFG.vigia]);
    let apagou = false;
    if (pv && S.vigia && estado.vigia === 'conectado') {
      let promovido = false;
      try {
        if (!pv.admin) { await S.admin.groupParticipantsUpdate(jid, [pv.id], 'promote'); promovido = true; await new Promise(r => setTimeout(r, 2500)); }
        await S.vigia.sendMessage(jid, { delete: chave });
        apagou = true; res.push('🗑️ mensagem apagada (pelo chip vigia, como admin temporario)');
      } catch (e) { res.push('⚠️ vigia nao conseguiu apagar (' + String(e.message || e).slice(0, 60) + ')'); }
      finally {
        if (promovido) {
          for (let t = 1; t <= 3; t++) {
            try { await S.admin.groupParticipantsUpdate(jid, [pv.id], 'demote'); res.push('↩️ chip vigia voltou a membro comum'); break; }
            catch (e) { if (t === 3) res.push('⚠️ NAO consegui tirar o admin do chip vigia: tire manualmente'); else await new Promise(r => setTimeout(r, 2000)); }
          }
        }
      }
    } else res.push('⚠️ chip vigia nao esta nesse grupo ou desconectado');
    if (!apagou) {
      try { await S.admin.sendMessage(jid, { delete: chave }); res.push('🗑️ ordem de apagar enviada pelo admin'); }
      catch (e) { res.push('⚠️ nao consegui apagar (' + String(e.message || e).slice(0, 60) + ')'); }
    }
    try { await S.admin.groupParticipantsUpdate(jid, [alvo], 'remove'); res.push('🚪 removido do grupo'); }
    catch (e) { res.push('⚠️ nao consegui remover (' + String(e.message || e).slice(0, 60) + ')'); }
    for (const s of [S.admin, S.vigia]) { try { await s.updateBlockStatus(alvo, 'block'); } catch (e) {} }
    res.push('⛔ bloqueado');
  } else if (CFG.modo !== 'ativo') res.push('🧪 MODO TESTE: so avisei, nao apaguei nem removi');
  else res.push('⚠️ o numero admin nao e admin desse grupo: nao consegui agir');

  if (CFG.modo === 'ativo' && souAdmin(m)) {
    const ok = await alertarGrupo(jid);
    res.push(ok ? '📣 alerta de golpe enviado no grupo' : '⏳ alerta no grupo ja enviado ha pouco (nao repeti)');
  }
  addLista(d.remetente);
  res.push('📛 na lista negra');
  if (CFG.modo === 'ativo') removerDosOutros(d.remetente, jid).catch(() => {});

  await avisar('🚨 GOLPE DETECTADO\n\nGrupo: ' + ((m && m.subject) || jid) + '\nNumero: +' + quem +
    '\nMensagem: ' + L.texto(msg) + '\n\n' + res.join('\n') +
    '\n\n👉 Denuncie o numero no WhatsApp (o robo nao consegue denunciar sozinho).');
}

// alerta no proprio grupo, pelo numero admin (no maximo 1 a cada 30 min por grupo)
const ultimoAlerta = new Map();
const TEXTO_ALERTA = process.env.ALERTA_TEXTO || ('⚠️ *ATENÇÃO: GOLPE APAGADO*\n\n' +
  'A mensagem apagada acima foi um *ataque hacker*, feito por uma falha do WhatsApp que deixa terceiros postarem no grupo.\n\n' +
  '❌ Não clique, não se cadastre e não faça Pix.\n✅ Só postamos pelo número do administrador: *+55 17 98112-2524*\n\n💜 Equipe Achados Futrica');
async function alertarGrupo(jid) {
  if (Date.now() - (ultimoAlerta.get(jid) || 0) < 30 * 60000) return false;
  ultimoAlerta.set(jid, Date.now());
  try {
    await S.admin.sendMessage(jid, { text: TEXTO_ALERTA }); // so texto (imagem chegava como "Aguardando mensagem")
    return true;
  } catch (e) { log.warn({ err: String(e) }, 'alerta no grupo falhou'); return false; }
}

// tira o golpista de todos os outros grupos onde o admin e admin
async function removerDosOutros(ids, exceto) {
  const todos = await S.admin.groupFetchAllParticipating();
  for (const jid of Object.keys(todos)) {
    if (jid === exceto) continue;
    const m = todos[jid];
    if (!souAdmin(m)) continue;
    const p = participanteNoGrupo(m, ids.map(L.base));
    if (p && !p.admin) { try { await S.admin.groupParticipantsUpdate(jid, [p.id], 'remove'); await avisar('🚪 Vigia: removi +' + L.base(p.id) + ' (lista negra) do grupo ' + m.subject); } catch (e) {} }
  }
}

// alguem entrou: se estiver na lista negra, sai na hora
// 29/12 (aprovado pelo Oscar, janela de 2 h): quem ENTROU ha pouco. Os golpistas entram pelo link e postam em minutos.
const JANELA_ENTRADA_H = 2;
const ENTR = path.join(DATA, 'entradas.json');
const entradas = new Map((() => { try { return Object.entries(JSON.parse(fs.readFileSync(ENTR, 'utf8'))); } catch (e) { return []; } })());
function registrarEntrada(ids) {
  const ag = Date.now(); ids.map(L.base).filter(Boolean).forEach(i => entradas.set(i, ag));
  try { const o = {}; entradas.forEach((v, k) => { if (ag - v < 86400000) o[k] = v; }); fs.writeFileSync(ENTR, JSON.stringify(o)); } catch (e) {}
}
function entrouHaPouco(ids) { return ids.map(L.base).some(i => entradas.has(i) && Date.now() - entradas.get(i) < JANELA_ENTRADA_H * 3600000); }

async function entrou(ev) {
  if (ev.action === 'add') registrarEntrada((ev.participants || []).flatMap(x => typeof x === 'string' ? [x] : [x.id, x.phoneNumber, x.lid]).filter(Boolean));
  if (ev.action !== 'add' || CFG.modo !== 'ativo') return;
  const ids = (ev.participants || []).map(x => typeof x === 'string' ? x : (x.id || x.phoneNumber || ''));
  const ruins = ids.filter(i => L.naLista(lista, [i]));
  if (!ruins.length) return;
  const m = await meta(ev.id, true);
  if (!souAdmin(m)) return;
  try { await S.admin.groupParticipantsUpdate(ev.id, ruins, 'remove'); await avisar('🚪 Vigia: numero da lista negra tentou entrar em ' + ((m && m.subject) || ev.id) + ' e foi removido: +' + ruins.map(L.base).join(', +')); }
  catch (e) { log.warn({ err: String(e) }, 'remover lista negra falhou'); }
}

// a cada 30 min confere se algum numero da lista negra esta nos grupos
async function varrerLista() {
  if (CFG.modo !== 'ativo' || !lista.length || estado.admin !== 'conectado') return;
  try { await removerDosOutros(lista, null); } catch (e) { log.warn({ err: String(e) }, 'varredura falhou'); }
}
setInterval(varrerLista, 30 * 60000);

// 29/12: confere se o chip vigia esta em todos os grupos do admin (sem ele, o golpe nao e visto)
let ultimaConferencia = '';
async function conferirGrupos() {
  if (estado.admin !== 'conectado' || estado.vigia !== 'conectado') return;
  try {
    const ga = await S.admin.groupFetchAllParticipating(), gv = await S.vigia.groupFetchAllParticipating();
    const faltam = Object.keys(ga).filter(j => souAdmin(ga[j]) && !gv[j]).map(j => ga[j].subject);
    const chave = faltam.sort().join('|');
    if (chave && chave !== ultimaConferencia) await avisar('⚠️ Vigia: o chip vigia (+' + CFG.vigia + ') NAO esta nestes grupos, entao golpe neles nao e visto:\n• ' + faltam.join('\n• ') + '\nAdicione o chip como membro comum.');
    ultimaConferencia = chave;
  } catch (e) { log.warn({ err: String(e) }, 'conferir grupos'); }
}
setTimeout(conferirGrupos, 90000);
setInterval(conferirGrupos, 6 * 3600000);

// ---------- painel simples (Railway usa para saber se esta vivo) ----------
http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify({ ...estado, modo: CFG.modo, lista_negra: lista.length }));
}).listen(process.env.PORT || 8080);

(async () => {
  if (!CFG.vigia || !CFG.admin) log.warn('Faltam VIGIA_NUMERO e/ou ADMIN_NUMERO');
  log.info('Vigia ligado (modo ' + CFG.modo + ')'); // 29/12: sem aviso no Telegram a cada reinicio
  await conectar('admin', CFG.admin);
  // 29/12: VIGIA_PAUSADO=1 deixa o chip vigia desligado (sem pedir codigo) ate o dono pedir
  if (String(process.env.VIGIA_PAUSADO || '0') === '1') log.info('chip vigia pausado (VIGIA_PAUSADO=1)');
  else await conectar('vigia', CFG.vigia);
})();
process.on('unhandledRejection', e => log.error({ err: String(e) }, 'erro'));
process.on('uncaughtException', e => log.error({ err: String(e && e.stack || e) }, 'erro nao tratado'));
// 29/12: quando o Railway troca de versao ele manda SIGTERM. Sai limpo (codigo 0) para nao contar como "crash".
let saindo = false;
for (const sinal of ['SIGTERM', 'SIGINT']) process.on(sinal, () => {
  if (saindo) return; saindo = true;
  log.info('encerrando (' + sinal + ')');
  try { if (S.admin) S.admin.ws && S.admin.ws.close(); } catch (e) {}
  try { if (S.vigia) S.vigia.ws && S.vigia.ws.close(); } catch (e) {}
  setTimeout(() => process.exit(0), 800);
});
