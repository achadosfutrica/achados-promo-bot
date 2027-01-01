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
  vigia2: L.num(process.env.VIGIA2_NUMERO || '551731550051'),
  admin: L.num(process.env.ADMIN_NUMERO),
  meus: String(process.env.MEUS_NUMEROS || '').split(/[,;\s]+/).map(L.num).filter(Boolean),
  modo: String(process.env.MODO || 'ativo').toLowerCase(),
  tg: process.env.TG_TOKEN || '',
  tgChat: process.env.TG_CHAT || ''
};
CFG.meus.push(CFG.admin, CFG.vigia, CFG.vigia2);
// 29/12: SEGUNDO CHIP VIGIA (0051). LIGADO em 29/12 a pedido do dono. Para desligar: variavel VIGIA2_ATIVO=0 no Railway.
// Os dois sao membros comuns e veem as mesmas mensagens; o primeiro que receber o golpe aciona, o outro nao repete.
const ativo2 = String(process.env.VIGIA2_ATIVO || '1') === '1' && CFG.vigia2 !== CFG.vigia;
const VIGIAS = ativo2 ? ['vigia', 'vigia2'] : ['vigia'];
const ehVigia = nome => nome === 'vigia' || nome === 'vigia2';
const rotulo = nome => nome === 'vigia2' ? 'VIGIA 2 (' + CFG.vigia2.slice(-4) + ')' : nome.toUpperCase();
const outroVigiando = nome => VIGIAS.some(n => n !== nome && estado[n] === 'conectado');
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
['5516982147552', '5512981623289', '573011373892', '558399134183'].forEach(i => { if (!lista.includes(i)) lista.push(i); });
// 29/12: removidos por engano (era aviso tecnico do WhatsApp, nao postagem). Sai da lista uma vez so.
const PERDAO = path.join(DATA, 'lista_corrigida_2912');
if (!fs.existsSync(PERDAO)) try {
  lista = lista.filter(i => !['559293416491', '239405939822699', '556181363930', '109324114358523'].includes(i));
  fs.writeFileSync(LISTA, JSON.stringify(lista, null, 1)); fs.writeFileSync(PERDAO, new Date().toISOString());
} catch (e) { console.error('corrigir lista: ' + e); }
function addLista(ids) {
  let mudou = false;
  ids.map(L.base).filter(i => i && !CFG.meus.includes(i)).forEach(i => { if (!lista.includes(i)) { lista.push(i); mudou = true; } });
  if (mudou) fs.writeFileSync(LISTA, JSON.stringify(lista, null, 1));
}

const dormir = ms => new Promise(r => setTimeout(r, ms));
const semToken = e => String((e && e.message) || e).split(CFG.tg || '\u0000').join('***');

// ---------- Telegram ----------
async function avisar(txt) {
  log.info({ aviso: txt });
  if (!CFG.tg || !CFG.tgChat) return;
  for (let t = 1; t <= 3; t++) { // 29/12: confere se o Telegram aceitou; se nao, tenta ate 3 vezes
    let espera = 3000 * t;
    try {
      const r = await fetch('https://api.telegram.org/bot' + CFG.tg + '/sendMessage', {
        method: 'POST', headers: { 'content-type': 'application/json' }, signal: AbortSignal.timeout(15000),
        body: JSON.stringify({ chat_id: CFG.tgChat, text: String(txt).slice(0, 4000), disable_web_page_preview: true })
      });
      if (r.ok) return;
      if (r.status === 429) { const j = await r.json().catch(() => ({})); espera = Math.min(((j.parameters && j.parameters.retry_after) || 5) * 1000, 60000); }
      log.warn('telegram recusou o aviso: status ' + r.status);
    } catch (e) { log.warn({ err: semToken(e) }, 'telegram falhou'); }
    if (t < 3) await dormir(espera);
  }
}

async function avisarFoto(buf, legenda) {
  if (!CFG.tg || !CFG.tgChat) { log.info(legenda); return; }
  try {
    const fd = new FormData();
    fd.append('chat_id', CFG.tgChat); fd.append('caption', legenda);
    fd.append('photo', new Blob([buf], { type: 'image/png' }), 'qr.png');
    const r = await fetch('https://api.telegram.org/bot' + CFG.tg + '/sendPhoto', { method: 'POST', body: fd });
    log.info('telegram foto: status ' + r.status); // 29/12: registra se o Telegram aceitou a foto
  } catch (e) { log.warn({ err: semToken(e) }, 'telegram foto falhou'); }
}

// a biblioteca fica muda, exceto falha ao abrir mensagem (para saber o motivo)
function ouvidor(nome) {
  const nada = () => {}, l = { level: 'error', trace: nada, debug: nada, info: nada, warn: nada, fatal: nada };
  l.child = () => l;
  l.error = (o, txt) => { try { if (/decrypt|handling message|processing message/.test(String(txt || ''))) { const e = o && (o.err || o.error); log.warn({ por: nome, id: o && o.key && o.key.id, de: o && o.key && o.key.participant, motivo: String((e && e.message) || e).slice(0, 120) }, 'biblioteca nao abriu'); } } catch (x) {} };
  return l;
}

// ---------- conexoes ----------
const pausado = String(process.env.VIGIA_PAUSADO || '0') === '1';
const S = { vigia: null, vigia2: null, admin: null };
const estado = { vigia: 'iniciando', admin: 'iniciando', golpes: 0, inicio: new Date().toISOString(), ultimo: null };

// 29/12: "pareado" = o WhatsApp confirmou o aparelho (creds.account). NAO usar creds.registered: a biblioteca so liga
// esse campo no pareamento por CODIGO; no pareamento por QR ele fica false para sempre (a queda passava em silencio).
const pareado = c => !!(c && c.me && c.me.id && (c.account || /:\d+@/.test(c.me.id)));
const usaQR = nome => ehVigia(nome) && String((nome === 'vigia2' ? process.env.VIGIA2_QR || '1' : process.env.VIGIA_QR) || '0') === '1'; // 0051: conectado por QR em 29/12 (manter ligado: escolhe a pasta da sessao)
function pastaDe(nome, numero) {
  if (nome === 'vigia2') return path.join(DATA, 'sessao_vigia' + (numero === '551731550051' ? '_v2' : '_' + numero)) + (usaQR(nome) ? '_qr' : ''); // sessao que o 0051 ja usava
  // cada chip vigia tem a sua sessao; no modo QR usa a sessao "_qr"
  return path.join(DATA, 'sessao_' + nome + (nome === 'vigia' ? (numero === '551731550051' ? '_v2' : '_' + numero) : '')) + (usaQR(nome) ? '_qr' : '');
}
const conviteEnviado = {};  // QR ou codigo: no maximo 1 por execucao (pedido do dono)
// 0051: 1 QR por PEDIDO do dono, mesmo que o robo reinicie. Para mandar outro, trocar o numero do pedido.
const PEDIDO_QR2 = '1', MARCA_QR2 = path.join(DATA, 'qr_vigia2_pedido_' + PEDIDO_QR2);
if (fs.existsSync(MARCA_QR2)) conviteEnviado.vigia2 = true;
const falhas = { admin: 0, vigia: 0, vigia2: 0 }, recusas = { admin: 0, vigia: 0, vigia2: 0 }, agendado = {}, tentando = {}, nascimento = {};
let saindo = false;

// copia de seguranca da chave: se o arquivo ficar cortado (desligou no meio da gravacao), volta a ultima copia boa
const lerCreds = f => { try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch (e) { return null; } };
function guardarCopia(pasta) {
  try {
    const f = path.join(pasta, 'creds.json');
    if (!pareado(lerCreds(f))) return;
    fs.copyFileSync(f, path.join(pasta, 'copia_creds.tmp')); fs.renameSync(path.join(pasta, 'copia_creds.tmp'), path.join(pasta, 'copia_creds.json'));
  } catch (e) { log.warn({ err: String(e) }, 'copia da chave'); }
}
function restaurarCopia(pasta) {
  try {
    const f = path.join(pasta, 'creds.json'), c = path.join(pasta, 'copia_creds.json');
    if (!lerCreds(f) && pareado(lerCreds(c))) { fs.copyFileSync(c, f); log.warn('chave cortada: restaurei a copia de seguranca'); }
  } catch (e) { log.warn({ err: String(e) }, 'restaurar chave'); }
}

// uma unica reconexao agendada por numero, com espera crescente (3 s ate 60 s)
function reconectar(nome, numero, ms) {
  if (saindo || agendado[nome]) return;
  const espera = ms === undefined ? Math.min(3000 * Math.pow(2, Math.min(falhas[nome]++, 5)), 60000) : ms;
  agendado[nome] = setTimeout(() => { agendado[nome] = null; ligar(nome, numero); }, espera);
}
async function ligar(nome, numero) {
  if (tentando[nome]) return;
  tentando[nome] = true;
  try { await conectar(nome, numero); }
  catch (e) { log.error({ err: String(e) }, 'conectar ' + nome + ' falhou'); estado[nome] = 'erro ao conectar'; tentando[nome] = false; reconectar(nome, numero); }
  finally { tentando[nome] = false; }
}

async function conectar(nome, numero) {
  const pasta = pastaDe(nome, numero);
  restaurarCopia(pasta);
  const { state, saveCreds } = await useMultiFileAuthState(pasta);
  if (state.creds.me && !pareado(state.creds)) {
    // sobra de um codigo que nao foi usado: com ela o WhatsApp derruba toda tentativa. Comeca limpo (nunca esteve conectada).
    log.info(nome + ': limpando tentativa de pareamento incompleta');
    fs.rmSync(pasta + '_incompleta', { recursive: true, force: true });
    fs.renameSync(pasta, pasta + '_incompleta'); // guarda, nao apaga
    return conectar(nome, numero);
  }
  if (nome === 'vigia2' && !pareado(state.creds) && !usaQR(nome)) { // sem conexao guardada: nao manda codigo sozinho
    estado[nome] = 'esperando pareamento'; queda[nome].avisou = true;
    await avisar('⚠️ Vigia: o ' + rotulo(nome) + ' esta ligado, mas a conexao dele nao vale mais. Me peca o QR para conectar de novo.');
    return;
  }
  let version;
  try { version = (await Promise.race([fetchLatestBaileysVersion({ timeout: 8000 }), dormir(10000).then(() => ({}))])).version; } catch (e) { version = undefined; }
  const sock = makeWASocket({
    ...(version ? { version } : {}), auth: state, logger: ouvidor(nome),
    browser: Browsers.macOS('Chrome'),
    markOnlineOnConnect: false, syncFullHistory: false, generateHighQualityLinkPreview: false,
    shouldSyncHistoryMessage: () => false
  });
  S[nome] = sock; nascimento[nome] = Date.now();
  let gravando = Promise.resolve();
  sock.ev.on('creds.update', () => { gravando = gravando.then(saveCreds).catch(e => log.error({ err: String(e) }, 'gravar chave ' + nome)); });

  if (!pareado(state.creds)) {
    if (!usaQR(nome) && !numero) { await avisar('⚠️ Vigia: falta o numero de ' + nome.toUpperCase() + ' nas variaveis.'); return; }
    sock.ev.on('connection.update', async (u) => {
      // so pede quando o WhatsApp ja respondeu (evento qr): pedir antes da "Connection Closed"
      if (!u.qr || conviteEnviado[nome]) return;
      conviteEnviado[nome] = true;
      if (nome === 'vigia2') try { fs.writeFileSync(MARCA_QR2, new Date().toISOString()); } catch (e) { log.warn({ err: String(e) }, 'marca do qr'); }
      try {
        if (usaQR(nome)) {
          log.info(nome + ': QR recebido do WhatsApp, enviando ao Telegram');
          estado[nome] = 'aguardando QR';
          await avisarFoto(await require('qrcode').toBuffer(u.qr, { width: 600, margin: 2 }),
            '📷 Vigia — conectar o chip ' + rotulo(nome) + ' pelo QR:\nNo celular do chip: WhatsApp > ⋮ > Aparelhos conectados > Conectar aparelho e aponte a câmera para este QR (abra o Telegram no computador). Vale cerca de 1 minuto. Este QR e enviado UMA vez so.');
        } else {
          const cod = await sock.requestPairingCode(numero);
          estado[nome] = 'aguardando codigo';
          await avisar('🔗 Vigia — conectar o numero ' + rotulo(nome) + ' (+' + numero + '):\n\n' +
            'No celular desse numero: WhatsApp > ⋮ > Aparelhos conectados > Conectar aparelho > "Conectar com numero de telefone" e digite:\n\n' + cod +
            '\n\n(vale cerca de 2 minutos; e enviado UMA vez so)');
        }
      } catch (e) { log.warn({ err: semToken(e) }, 'convite de pareamento falhou'); }
    });
  }

  sock.ev.on('connection.update', async (u) => {
    if (S[nome] !== sock) return; // conexao antiga, ja substituida
    if (u.connection === 'open') {
      estado[nome] = 'conectado'; falhas[nome] = 0; recusas[nome] = 0;
      aprenderMeus([sock.user && sock.user.id, sock.user && sock.user.lid]);
      log.info(nome + ' conectado com os ids ' + idsDe(nome).join(' / '));
      log.info(nome + ' conectado');
      gravando.then(() => guardarCopia(pasta));
      setTimeout(() => desbloquearMeus(nome, sock), 20000);
      if (nome === 'admin') { setTimeout(varrerLista, 5000); setTimeout(rebaixarPendentes, 10000); }
      setTimeout(conferirGrupos, 60000);
    }
    if (u.connection === 'close') {
      const cod = u.lastDisconnect && u.lastDisconnect.error && u.lastDisconnect.error.output && u.lastDisconnect.error.output.statusCode;
      estado[nome] = 'desconectado (' + cod + ')';
      log.info(nome + ' desconectou, motivo ' + cod);
      await gravando; // a chave precisa estar no disco antes de reconectar (importante logo depois do QR)
      if (!pareado(state.creds)) {
        if (conviteEnviado[nome]) { estado[nome] = 'esperando novo pareamento'; log.info(nome + ': convite venceu sem uso; nao mando outro sozinho'); return; }
        return reconectar(nome, numero);
      }
      if (cod === DisconnectReason.restartRequired) return reconectar(nome, numero, 1500); // normal logo depois de parear
      if (cod === DisconnectReason.loggedOut) {
        // confirma antes de descartar: so depois de 2 recusas seguidas a sessao e considerada perdida
        if (++recusas[nome] < 2) return reconectar(nome, numero, 5000);
        recusas[nome] = 0;
        const velha = pasta + '_perdida';
        try { fs.rmSync(velha, { recursive: true, force: true }); fs.renameSync(pasta, velha); } catch (e) { log.error({ err: String(e) }, 'guardar sessao perdida'); }
        await avisar('❌ Vigia: o numero ' + rotulo(nome) + ' foi desconectado do WhatsApp. ' + (ehVigia(nome) ? (outroVigiando(nome) ? 'O outro chip continua vigiando.' : 'Sem ele o golpe NAO e visto.') : 'Sem ele o golpe NAO e apagado.') + (conviteEnviado[nome] ? ' Me peca para conectar de novo.' : ' Vou mandar 1 convite para conectar de novo.'));
        queda[nome].avisou = true;
        if (conviteEnviado[nome]) { estado[nome] = 'esperando novo pareamento'; return; }
        return reconectar(nome, numero, 5000);
      }
      reconectar(nome, numero, cod === DisconnectReason.connectionReplaced ? 60000 : undefined);
    }
  });

  // qualquer mudanca no grupo descarta os dados guardados (quem e admin, se so admin posta)
  sock.ev.on('groups.update', l => (l || []).forEach(g => { if (g && g.id && !g.participants) metaCache.delete(g.id); }));
  sock.ev.on('group-participants.update', ev => metaCache.delete(ev.id));
  sock.ws.on('CB:message', node => { try { anotarTipo(node); escutarBruta(nome, node); } catch (e) { log.warn({ err: String(e) }, 'envelope'); } });
  if (ehVigia(nome)) sock.ev.on('messages.upsert', ({ messages, type }) => messages.forEach(m => {
    m._por = nome; notarMudanca(m);
    // 29/12: registra no log TODA mensagem de grupo que o vigia recebe (para saber se o golpe chega ate ele)
    if (m.key && m.key.id) marcar(chegou, m.key.id);
    try { const k = m.key || {}; if ((k.remoteJid || '').endsWith('@g.us')) log.info({ rec: 1, por: nome, g: k.remoteJid, de: k.participant, alt: k.participantAlt || k.participantPn, tipo: m.message ? Object.keys(m.message).join(',') : ('stub' + m.messageStubType), up: type, proto: m.message && m.message.protocolMessage ? m.message.protocolMessage.type : undefined }, 'msg grupo'); } catch (e) {}
    tratar(m).catch(e => log.error(e));
  }));
  if (nome === 'admin') sock.ev.on('messages.upsert', ({ messages }) => messages.forEach(m => { try { olharPeloAdmin(m); } catch (e) {} }));
  if (nome === 'admin') sock.ev.on('group-participants.update', (ev) => entrou(ev).catch(e => log.error(e)));
  if (ehVigia(nome)) sock.ev.on('group-participants.update', (ev) => { if (ev.action === 'add') registrarEntrada((ev.participants || []).flatMap(x => typeof x === 'string' ? [x] : [x.id, x.phoneNumber, x.lid]).filter(Boolean)); });
}

// metadados do grupo vistos pelo ADMIN (com cache de 10 min)
const metaCache = new Map();
// 29/12: aprende os outros ids (lid) dos MEUS numeros, para nunca agir contra eles
function aprenderMeus(ids) {
  ids.filter(Boolean).map(L.base).forEach(i => { if (i && !CFG.meus.includes(i)) CFG.meus.push(i); });
  const antes = lista.length;
  lista = lista.filter(i => !CFG.meus.includes(i));
  if (lista.length !== antes) try { fs.writeFileSync(LISTA, JSON.stringify(lista, null, 1)); } catch (e) {}
}
function aprenderDoGrupo(m) {
  ((m && m.participants) || []).forEach(p => { const i = L.idsDoParticipante(p); if (i.some(x => CFG.meus.includes(x)) && i.some(x => !CFG.meus.includes(x))) aprenderMeus(i); });
  return m;
}
function idsDe(nome) {
  const u = (S[nome] && S[nome].user) || {};
  return [...new Set([CFG[nome], L.base(u.id), L.base(u.lid)].filter(Boolean))];
}
async function desbloquearMeus(nome, sock) { // desfaz bloqueio errado entre os meus numeros (so mexe se existir)
  try { for (const j of await sock.fetchBlocklist()) if (CFG.meus.includes(L.base(j))) await sock.updateBlockStatus(j, 'unblock'); }
  catch (e) { log.warn({ err: String(e) }, 'conferir bloqueios ' + nome); }
}
async function meta(jid, forcar) {
  const c = metaCache.get(jid);
  if (!forcar && c && Date.now() - c.t < 600000) return c.m;
  if (!S.admin || estado.admin !== 'conectado') return c ? c.m : null;
  try { const m = aprenderDoGrupo(await S.admin.groupMetadata(jid)); metaCache.set(jid, { t: Date.now(), m }); return m; }
  catch (e) { return null; } // admin nao esta nesse grupo
}

function souAdmin(m) {
  return !!(m && (m.participants || []).some(p => p.admin && L.idsDoParticipante(p).some(i => idsDe('admin').includes(i))));
}

function participanteNoGrupo(m, ids) {
  return (m.participants || []).find(p => L.idsDoParticipante(p).some(i => ids.includes(i)));
}

const vistos = new Set();
const DIAG = path.join(DATA, 'avisos_fechadas.json');
const diag = new Map((() => { try { return Object.entries(JSON.parse(fs.readFileSync(DIAG, 'utf8'))); } catch (e) { return []; } })());
function salvarDiag() { try { const o = {}; const lim = Date.now() - 2 * 86400000; diag.forEach((v, k) => { if (v > lim) o[k] = v; }); fs.writeFileSync(DIAG, JSON.stringify(o)); } catch (e) {} }
const cifradas = new Map();
// 29/12: tipo que o WhatsApp declara no envelope. Serve so para mensagem que NAO abriu: reacao e voto de membro
// tambem chegam fechados e nao sao golpe.
const tiposEnvelope = new Map();
// 01/01: o WhatsApp marca com decrypt-fail=hide o que nao aparece na conversa (ex.: a etiqueta de membro que o celular manda
// sozinho ao entrar). Um golpista com programa adulterado poderia usar a mesma marca: por isso a protecao continua igual, so o aviso muda.
const ocultas = new Set();
function anotarTipo(node) {
  const a = (node && node.attrs) || {};
  if (!a.id || !String(a.from || '').endsWith('@g.us')) return;
  const filhos = Array.isArray(node.content) ? node.content : [];
  const encs = filhos.filter(c => c && c.tag === 'enc');
  if (encs.length && encs.every(c => (c.attrs || {})['decrypt-fail'] === 'hide')) marcar(ocultas, a.id);
  const voto = filhos.some(c => c && c.tag === 'meta' && c.attrs && c.attrs.polltype === 'vote');
  tiposEnvelope.set(a.id, a.type === 'reaction' ? 'reacao' : voto ? 'voto' : 'outro');
  if (tiposEnvelope.size > 3000) tiposEnvelope.delete(tiposEnvelope.keys().next().value);
}

// 29/12 (golpe das 10:31): a biblioteca DESCARTA em silencio mensagens que nao abre (chave repetida/ausente, tipo msmsg):
// confirma o recebimento e nao avisa ninguem. Por isso o robo escuta o envelope bruto, antes desse descarte.
// Se o envelope chegou e a mensagem nao apareceu em alguns segundos, ela e tratada como mensagem fechada.
// So nos MEUS grupos (98112 admin e so admins postam): o 98112 participa de outros grupos, que nao sao da conta do robo.
const chegou = new Set();
const vigiados = new Set();
function anotarVigiados(todos) { vigiados.clear(); Object.keys(todos || {}).forEach(j => { if (todos[j].announce && souAdmin(todos[j])) vigiados.add(j); }); }
// segundo olho: se o 98112 receber de um nao-admin algo que o chip vigia nao tratou, trata tambem
function olharPeloAdmin(m) {
  const k = (m && m.key) || {};
  if (!k.id || k.fromMe || !vigiados.has(k.remoteJid) || L.idsDoRemetente(m).some(i => CFG.meus.includes(i))) return;
  marcar(chegou, k.id);
  setTimeout(() => { if (!vistos.has(k.id)) tratar(m).catch(e => log.error({ err: String(e) }, 'tratar pelo admin')); }, 3000);
}
function escutarBruta(nome, node) {
  const a = (node && node.attrs) || {};
  if (!a.id || !a.participant || !vigiados.has(a.from)) return;
  const quem = [a.participant, a.participant_pn, a.participant_lid].filter(Boolean);
  if (quem.map(L.base).some(i => CFG.meus.includes(i))) return;
  const filhos = Array.isArray(node.content) ? node.content : [];
  const encs = filhos.filter(c => c && (c.tag === 'enc' || c.tag === 'unavailable')).map(c => (c.tag === 'enc' ? (c.attrs || {}).type : 'indisponivel')).join('+');
  log.info({ bruta: 1, por: nome, id: a.id, g: a.from, de: a.participant, alt: a.participant_pn, tipo: a.type, enc: encs, edit: a.edit, falha: filhos.filter(c => c && c.tag === 'enc').map(c => (c.attrs || {})['decrypt-fail']).filter(Boolean).join('+') || undefined }, 'envelope de membro');
  if (a.edit || ['reacao', 'voto'].includes(tiposEnvelope.get(a.id))) return; // edicao/apagar da propria pessoa, reacao e voto
  setTimeout(() => {
    if (vistos.has(a.id) || chegou.has(a.id)) return; // apareceu pelo caminho normal
    log.warn({ id: a.id, g: a.from, de: a.participant, enc: encs }, 'mensagem descartada pela biblioteca: tratando pelo envelope');
    tratar({ key: { remoteJid: a.from, fromMe: false, id: a.id, participant: a.participant, participantPn: a.participant_pn, participantLid: a.participant_lid },
      messageTimestamp: +a.t || undefined, messageStubType: 2, _por: nome }).catch(e => log.error({ err: String(e) }, 'tratar envelope'));
  }, a.offline ? 30000 : 4000);
}

const fechadasAvisadas = new Set();
function marcar(conj, id) { conj.add(id); if (conj.size > 5000) conj.delete(conj.values().next().value); }

// 29/12: lembra em disco (7 dias) as mensagens ja resolvidas: aviso tecnico que abriu, ou trancada ja tratada. O WhatsApp
// entrega a mesma mensagem de novo quando a conexao cai; sem isto o robo repetia o aviso depois de reiniciar.
// So vale para copia TRANCADA: se a mesma mensagem chegar aberta e for postagem, e tratada normalmente.
const RESOLV = path.join(DATA, 'mensagens_resolvidas.json');
const resolvidas = new Map((() => { try { return Object.entries(JSON.parse(fs.readFileSync(RESOLV, 'utf8'))); } catch (e) { return []; } })());
let gravarResolv = null;
function salvarResolvidas() {
  clearTimeout(gravarResolv); gravarResolv = null;
  try {
    const lim = Date.now() - 7 * 86400000; resolvidas.forEach((v, k) => { if (!(v > lim)) resolvidas.delete(k); });
    fs.writeFileSync(RESOLV + '.tmp', JSON.stringify(Object.fromEntries(resolvidas))); fs.renameSync(RESOLV + '.tmp', RESOLV);
  } catch (e) { log.warn({ err: String(e) }, 'gravar mensagens resolvidas'); }
}
function resolver(id) {
  resolvidas.set(id, Date.now()); if (resolvidas.size > 5000) resolvidas.delete(resolvidas.keys().next().value);
  if (!gravarResolv) gravarResolv = setTimeout(salvarResolvidas, 3000);
}
async function tratar(msg) {
  const id = msg.key && msg.key.id;
  if (!id || vistos.has(id)) return;
  const jid = msg.key.remoteJid || '';
  if (!jid.endsWith('@g.us')) return;
  // mensagem que ainda nao abriu NAO entra em 'vistos': o WhatsApp costuma mandar de novo ja aberta, e ai ela e tratada.
  if (L.fechada(msg)) {
    if (['reacao', 'voto'].includes(tiposEnvelope.get(id))) return;
    if (cifradas.has(id) || fechadasAvisadas.has(id) || resolvidas.has(id)) return;
    cifradas.set(id, Date.now());
    // 29/12: ESPERA a copia aberta antes de julgar. Quem acabou de entrar manda avisos tecnicos que chegam trancados e
    // abrem uns 10 s depois. Se nao abrir: recem-chegado -> apaga so a mensagem, por precaucao; antigo -> so avisa.
    const recente = entrouHaPouco(L.idsDoRemetente(msg));
    setTimeout(() => {
      cifradas.delete(id);
      if (vistos.has(id)) return;
      if (recente) msg._precaucao = true;
      marcar(fechadasAvisadas, id); // so evita repetir o aviso; se abrir depois, ainda e tratada
      tratarCore(msg).then(() => resolver(id)).catch(e => log.error({ err: String(e) }, 'tratar fechada'));
    }, recente ? 30000 : 90000);
    return;
  }
  marcar(vistos, id);
  if (msg.message && !msg.key.fromMe && L.classe(msg) === 'nada' && !L.idsDoRemetente(msg).some(i => CFG.meus.includes(i))) resolver(id);
  return tratarCore(msg);
}

// pede a mudanca e CONFERE a resposta: o WhatsApp responde "recusado" por pessoa, sem dar erro
async function mudar(jid, quem, acao) {
  const r = await S.admin.groupParticipantsUpdate(jid, [quem], acao);
  const ruim = (r || []).find(x => String(x.status) !== '200');
  if (ruim) { const e = new Error('WhatsApp recusou, codigo ' + ruim.status); e.status = String(ruim.status); throw e; }
}
const mostrar = p => L.base(p.jid || p.phoneNumber || p.id);
const erro = e => String((e && e.message) || e).slice(0, 60);
async function esperarConexao(nome, ms) { const fim = Date.now() + ms; while (estado[nome] !== 'conectado' && Date.now() < fim) await dormir(1000); return estado[nome] === 'conectado'; }

// chip vigia promovido por instantes: fica anotado em disco; se o robo cair no meio, tira o admin quando voltar
const PEND = path.join(DATA, 'vigia_admin_temporario.json');
let pendentes = {}; try { pendentes = JSON.parse(fs.readFileSync(PEND, 'utf8')) || {}; } catch (e) { pendentes = {}; }
const ocupado = new Set();
function gravarPend() { try { fs.writeFileSync(PEND, JSON.stringify(pendentes)); } catch (e) { log.warn({ err: String(e) }, 'gravar pendentes'); } }
async function rebaixar(jid, quem) { await mudar(jid, quem, 'demote'); delete pendentes[jid]; gravarPend(); }
async function rebaixarPendentes() {
  if (estado.admin !== 'conectado') return;
  for (const jid of Object.keys(pendentes)) { if (ocupado.has(jid)) continue;
    try {
      const g = await meta(jid, true), pv = g && participanteNoGrupo(g, [L.base(pendentes[jid]), ...VIGIAS.flatMap(idsDe)]);
      if (g && (!pv || !pv.admin)) { delete pendentes[jid]; gravarPend(); continue; } // ja esta como membro comum
      await rebaixar(jid, pendentes[jid]); log.info('chip vigia voltou a membro comum em ' + jid); } catch (e) { log.warn({ err: erro(e) }, 'tirar admin temporario'); } }
}

const punidos = new Map(); // jid|id -> hora (as outras mensagens do mesmo golpista ainda precisam ser apagadas)
function punidoHaPouco(jid, ids) { return ids.some(i => Date.now() - (punidos.get(jid + '|' + i) || 0) < 15 * 60000); }

// quem postou com o grupo aberto, ou quando ainda era admin, nao fez nada errado (a mensagem pode chegar atrasada ao robo)
const restritoDesde = new Map(); // grupo -> hora em que fechou; grupo|pessoa -> hora em que deixou de ser admin
const seg = t => Number(t && t.toNumber ? t.toNumber() : t) || 0;
function notarMudanca(m) {
  const j = m && m.key && m.key.remoteJid, q = (m && m.messageStubParameters) || [];
  if (m && m.messageStubType === 26 && q[0] === 'on') restritoDesde.set(j, seg(m.messageTimestamp));
  if (m && m.messageStubType === 30) q.forEach(x => restritoDesde.set(j + '|' + L.base(x), seg(m.messageTimestamp)));
}
function antesDaRestricao(msg, ids) {
  const t = seg(msg.messageTimestamp), j = msg.key.remoteJid;
  return t > 0 && [j, ...ids.map(i => j + '|' + i)].some(k => restritoDesde.has(k) && t <= restritoDesde.get(k));
}
async function tratarCore(msg) {
  // mensagem atrasada: espera chegar tambem o aviso de "grupo fechou" / "deixou de ser admin", se houver
  const atraso = Date.now() / 1000 - seg(msg.messageTimestamp);
  if (seg(msg.messageTimestamp) && atraso > 60 && !L.fechada(msg) && L.classe(msg) !== 'nada') await dormir(8000);
  const id = msg.key.id, jid = msg.key.remoteJid;
  let m = await meta(jid);
  for (const n of VIGIAS) if (!m && S[n]) { try { m = aprenderDoGrupo(await S[n].groupMetadata(jid)); } catch (e) {} } // admin fora do grupo: usa a visao do vigia
  let d = L.decidir(msg, m, CFG.meus);
  if (d.agir) { const f = await meta(jid, true); if (f) m = f; d = L.decidir(msg, m, CFG.meus); } // confirma com dados frescos
  const nomeG = (m && m.subject) || jid;
  if (d.agir && !L.fechada(msg) && antesDaRestricao(msg, d.remetente)) {
    log.info({ id, g: jid }, 'postada quando ainda podia (grupo aberto ou autor era admin): ignorada');
    return;
  }
  if (d.duvida) { // tipo de mensagem que nao conheco: nunca apaga nem remove, so avisa
    const k = 'cifra' + d.remetente[0], p0 = m && participanteNoGrupo(m, d.remetente);
    if (Date.now() - (diag.get(k) || 0) > 24 * 3600000) { diag.set(k, Date.now()); salvarDiag();
      await avisar('🔎 Vigia: algo diferente em ' + nomeG + ' de +' + (p0 ? mostrar(p0) : d.remetente[0]) + ' (tipo: ' + Object.keys(msg.message || {}).join(', ').slice(0, 150) + '). NAO apaguei nem removi: confira no grupo.'); }
    return;
  }
  if (!d.agir) {
    // diagnostico: avisa (no maximo 1x a cada 15 min por motivo) quando ignora algo suspeito
    const rem = L.idsDoRemetente(msg);
    const meu = rem.some(r => CFG.meus.includes(r));
    if (!meu && !msg.key.fromMe && ['grupo nao monitorado', 'sem remetente'].includes(d.motivo)) {
      const k = d.motivo + jid;
      if (Date.now() - (diag.get(k) || 0) > 15 * 60000) { diag.set(k, Date.now());
        await avisar('🔎 Vigia (diagnostico): ignorei uma mensagem em ' + nomeG + ' de +' + (rem[0] || '?') + ' — motivo: ' + d.motivo + '. Me mande este aviso.'); }
    }
    return;
  }

  const p = participanteNoGrupo(m, d.remetente);
  const ids = [...new Set([...d.remetente, ...(p ? L.idsDoParticipante(p) : [])])];
  if (p && p.admin) return; // seguranca: nunca age contra um admin
  if (ids.some(i => CFG.meus.includes(i))) return; // nunca contra os meus
  const quem = p ? mostrar(p) : d.remetente[0];
  if (L.fechada(msg) && msg._precaucao && p) {
    if (!filas.has(jid)) filas.set(jid, []);
    filas.get(jid).push({ msg, m, p, ids, quem, so: true });
    if (!ocupado.has(jid)) { ocupado.add(jid); rodarFila(jid); }
    return;
  }
  if (L.fechada(msg)) {
    // mensagem que nao abre -> SO avisa
    const k = 'cifra' + quem;   // no maximo 1 aviso por numero a cada 24 h
    if (Date.now() - (diag.get(k) || 0) > 24 * 3600000) { diag.set(k, Date.now()); salvarDiag();
      await avisar('🔎 Possivel golpe em ' + nomeG + ' de +' + quem + ' (mensagem que o WhatsApp nao deixou abrir). NAO agi: confira no grupo.\n[ids: ' + ids.join(',') + ' | membro: ' + (p ? 'comum' : 'nao achado') + ']'); }
    return;
  }
  if (!p && !punidoHaPouco(jid, ids)) {
    // nao achei o remetente na lista de membros (pode ser formato de id diferente): so aviso, nao removo ninguem
    await avisar('🚨 Possivel golpe em ' + nomeG + ' de +' + quem + ', mas nao achei esse numero na lista de membros, entao NAO agi. Mensagem: ' + L.texto(msg));
    return;
  }
  if (!filas.has(jid)) filas.set(jid, []);
  filas.get(jid).push({ msg, m, p, ids, quem });
  if (!ocupado.has(jid)) { ocupado.add(jid); rodarFila(jid); }
}
function rodarFila(jid) {
  esvaziarFila(jid).catch(e => log.error({ err: String(e) }, 'fila')).finally(() => { if (filas.get(jid).length) rodarFila(jid); else ocupado.delete(jid); });
}

// 29/12: um grupo por vez. Varias mensagens seguidas do golpista sao apagadas numa unica promocao do chip vigia.
const filas = new Map();
async function esvaziarFila(jid) {
  const fila = filas.get(jid);
  while (fila.length) { const lote = fila.splice(0); try { await agir(jid, lote, fila); } catch (e) { log.error({ err: String(e) }, 'agir'); await avisar('⚠️ Vigia: erro ao tratar golpe em ' + ((lote[0].m && lote[0].m.subject) || jid) + ' (' + erro(e) + '). Confira o grupo.'); } }
}

// quem apaga: de preferencia o chip que recebeu a mensagem; se ele nao puder, o outro. Com um chip so, e sempre ele.
function escolherVigia(m, por) {
  const c = [...new Set([por, ...VIGIAS])].filter(n => VIGIAS.includes(n) && S[n] && participanteNoGrupo(m, idsDe(n)));
  return c.find(n => estado[n] === 'conectado') || c[0] || 'vigia';
}
async function agir(jid, lote, fila) {
  const res = [], m = lote[0].m, nomeG = (m && m.subject) || jid;
  const marcarPunidos = l => l.forEach(x => !x.so && x.ids.forEach(i => punidos.set(jid + '|' + i, Date.now())));
  marcarPunidos(lote);
  const ativo = CFG.modo === 'ativo', podeAgir = ativo && souAdmin(m);
  if (podeAgir) {
    const chave = x => ({ remoteJid: jid, fromMe: false, id: x.msg.key.id, participant: x.msg.key.participant });
    if (!(await esperarConexao('admin', 120000))) res.push('⚠️ numero admin sem conexao');
    // o VIGIA recebeu a mensagem: vira admin por instantes, apaga e volta a ser membro comum
    const nv = escolherVigia(m, lote[0].msg._por), pv = participanteNoGrupo(m, idsDe(nv));
    const feitas = new Set();
    if (pv && S[nv] && (await esperarConexao(nv, 20000))) {
      let promovido = false;
      try {
        if (!pv.admin) { pendentes[jid] = pv.id; gravarPend(); promovido = true;
          try { await mudar(jid, pv.id, 'promote'); } catch (e) { if (e.status) { promovido = false; delete pendentes[jid]; gravarPend(); } throw e; }
          await dormir(2500); }
        for (let volta = 0; volta < 2; volta++) {
          if (volta) { const mais = fila.splice(0); if (!mais.length) break; marcarPunidos(mais); lote.push(...mais); } // chegaram durante a espera
          for (const x of lote) { if (feitas.has(x)) continue; await S[nv].sendMessage(jid, { delete: chave(x) }); feitas.add(x); }
        }
      } catch (e) { res.push('⚠️ vigia nao conseguiu apagar (' + erro(e) + ')'); }
      finally {
        if (promovido) for (let t = 1; t <= 3; t++) {
          try { await rebaixar(jid, pv.id); res.push('↩️ chip vigia voltou a membro comum'); break; }
          catch (e) { if (t === 3) res.push('⚠️ ainda nao tirei o admin do chip vigia: sigo tentando a cada minuto'); else await dormir(2000); }
        }
      }
      if (feitas.size) res.unshift('🗑️ ' + (feitas.size > 1 ? feitas.size + ' mensagens apagadas' : 'mensagem apagada') + ' (pelo chip vigia, como admin temporario)');
    } else res.push('⚠️ chip vigia nao esta nesse grupo ou desconectado');
    for (const x of lote) if (!feitas.has(x)) {
      try { await S.admin.sendMessage(jid, { delete: chave(x) }); res.push('🗑️ ordem de apagar enviada pelo admin'); }
      catch (e) { res.push('⚠️ nao consegui apagar (' + erro(e) + ')'); }
    }
  } else if (!ativo) res.push('🧪 MODO TESTE: so avisei, nao apaguei nem removi');
  else res.push('⚠️ o numero admin nao e admin desse grupo: nao consegui agir');

  if (lote.every(x => x.so)) { // so precaucao: a pessoa fica no grupo, sem lista negra e sem alerta
    // 01/01: aviso interno do WhatsApp que nao abriu: apagado em silencio. So avisa se a mesma pessoa repetir no grupo em 24 h ou se algo falhar
    const interno = !res.some(r => r.startsWith('⚠️')) && new Set(lote.map(x => x.quem)).size === lote.length && lote.every(x => ocultas.has(x.msg.key.id));
    const repetiu = lote.some(x => Date.now() - (diag.get('oculta' + jid + x.quem) || 0) < 24 * 3600000);
    lote.forEach(x => diag.set('oculta' + jid + x.quem, Date.now())); salvarDiag();
    if (interno && !repetiu) { log.info({ g: jid, de: lote.map(x => x.quem), ids: lote.map(x => x.msg.key.id) }, 'aviso interno de recem-chegado nao abriu: apagado por precaucao, sem alerta'); return; }
    const k = 'cifra' + lote[0].quem;
    if (Date.now() - (diag.get(k) || 0) > 24 * 3600000) { diag.set(k, Date.now()); salvarDiag();
      await avisar('🔎 Possivel golpe em ' + nomeG + ' de +' + [...new Set(lote.map(x => x.quem))].join(', +') + ' (acabou de entrar; mensagem que o WhatsApp nao deixou abrir).\n\n' + res.join('\n') +
        '\n\nFoi por precaucao: NAO removi a pessoa. Pode ser so um aviso tecnico do WhatsApp.'); }
    return;
  }
  estado.golpes++; estado.ultimo = new Date().toISOString();
  // cada golpista uma vez
  const pessoas = new Map(); lote.forEach(x => { if (!x.so && x.p && !pessoas.has(x.p.id)) pessoas.set(x.p.id, x); });
  for (const x of pessoas.values()) {
    if (podeAgir) {
      let saiu = false;
      for (let t = 1; t <= 2 && !saiu; t++) {
        try { await mudar(jid, x.p.id, 'remove'); saiu = true; res.push('🚪 removido do grupo'); }
        catch (e) { if (e.status === '404') { saiu = true; res.push('🚪 ja tinha saido do grupo'); } else if (t === 2) res.push('⚠️ NAO consegui remover (' + erro(e) + '): remova manualmente'); else await dormir(2000); }
      }
      let bloqueou = false;
      for (const s of [S.admin, ...VIGIAS.map(n => S[n])]) for (const alvo of [...new Set([x.p.id, x.p.jid, x.p.lid].filter(Boolean))]) {
        try { await s.updateBlockStatus(alvo, 'block'); bloqueou = true; break; } catch (e) {}
      }
      res.push(bloqueou ? '⛔ bloqueado' : '⚠️ o WhatsApp nao aceitou o bloqueio');
    }
    addLista(x.ids);
    res.push('📛 na lista negra');
  }
  if (podeAgir) {
    const ok = await alertarGrupo(jid);
    res.push(ok ? '📣 alerta de golpe enviado no grupo' : ok === null ? '⚠️ nao consegui enviar o alerta no grupo' : '⏳ alerta no grupo ja enviado ha pouco (nao repeti)');
  }
  if (ativo) for (const x of pessoas.values()) removerDosOutros(x.ids, jid).catch(e => log.warn({ err: String(e) }, 'remover dos outros'));

  const reais = lote.filter(x => !x.so);
  await avisar('🚨 GOLPE DETECTADO\n\nGrupo: ' + nomeG + '\nNumero: +' + [...new Set(reais.map(x => x.quem))].join(', +') +
    '\nMensagem: ' + L.texto(reais[0].msg) + '\n\n' + res.join('\n') +
    '\n\n👉 Denuncie o numero no WhatsApp (o robo nao consegue denunciar sozinho).');
}

// alerta no proprio grupo, pelo numero admin (no maximo 1 a cada 30 min por grupo)
const ultimoAlerta = new Map();
const TEXTO_ALERTA = process.env.ALERTA_TEXTO || ('⚠️ *ATENÇÃO: GOLPE APAGADO*\n\n' +
  'A mensagem apagada acima foi um *ataque hacker*, feito por uma falha do WhatsApp que deixa terceiros postarem no grupo.\n\n' +
  '❌ Não clique, não se cadastre e não faça Pix.\n✅ Só postamos pelo número do administrador: *+55 17 98112-2524*\n\n💜 Equipe Achados Futrica');
async function alertarGrupo(jid) {
  if (Date.now() - (ultimoAlerta.get(jid) || 0) < 30 * 60000) return false;
  try {
    await S.admin.sendMessage(jid, { text: TEXTO_ALERTA }); // so texto (imagem chegava como "Aguardando mensagem")
    ultimoAlerta.set(jid, Date.now());
    return true;
  } catch (e) { log.warn({ err: String(e) }, 'alerta no grupo falhou'); return null; }
}

// tira o golpista de todos os outros grupos onde o admin e admin
async function removerDosOutros(ids, exceto) {
  const todos = await S.admin.groupFetchAllParticipating();
  Object.values(todos).forEach(aprenderDoGrupo); anotarVigiados(todos);
  const ruins = ids.map(L.base).filter(i => i && !CFG.meus.includes(i));
  for (const jid of Object.keys(todos)) {
    if (jid === exceto) continue;
    const m = todos[jid];
    if (!souAdmin(m)) continue;
    for (const p of (m.participants || [])) { // 29/12: todos os da lista, nao so o primeiro de cada grupo
      const i = L.idsDoParticipante(p);
      if (p.admin || i.some(x => CFG.meus.includes(x)) || !i.some(x => ruins.includes(x))) continue;
      try { await mudar(jid, p.id, 'remove'); addLista(i); await avisar('🚪 Vigia: removi +' + mostrar(p) + ' (lista negra) do grupo ' + m.subject); }
      catch (e) { log.warn({ err: String(e) }, 'remover da lista negra em ' + m.subject); }
      await dormir(1500);
    }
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
  // 29/12: nos grupos novos o WhatsApp avisa so o id interno (lid); busca o telefone na lista do grupo para comparar
  const ids = (ev.participants || []).flatMap(x => typeof x === 'string' ? [x] : [x.id, x.phoneNumber, x.lid]).filter(Boolean).map(L.base);
  const m = await meta(ev.id, true);
  if (!m || !souAdmin(m)) return;
  for (const p of (m.participants || [])) {
    const i = L.idsDoParticipante(p);
    if (p.admin || !i.some(x => ids.includes(x)) || i.some(x => CFG.meus.includes(x)) || !L.naLista(lista, i)) continue;
    try { await mudar(ev.id, p.id, 'remove'); addLista(i); await avisar('🚪 Vigia: numero da lista negra tentou entrar em ' + (m.subject || ev.id) + ' e foi removido: +' + mostrar(p)); }
    catch (e) { log.warn({ err: String(e) }, 'remover lista negra falhou'); }
  }
}

// a cada 30 min confere se algum numero da lista negra esta nos grupos
async function varrerLista() {
  if (CFG.modo !== 'ativo' || !lista.length || estado.admin !== 'conectado') return;
  try { await removerDosOutros(lista, null); } catch (e) { log.warn({ err: String(e) }, 'varredura falhou'); }
}
setInterval(varrerLista, 30 * 60000);

// 29/12: confere se o chip vigia esta em todos os grupos do admin (sem ele, o golpe nao e visto)
const ultimaConferencia = {}, ultimoCego = {}; let conferindo = false;
// 29/12: grupos ainda sem divulgacao: o dono dispensou o vigia por enquanto (nao avisa sobre eles).
// QUANDO UM DELES ABRIR AO PUBLICO: tirar daqui e deixar o chip vigia como membro comum.
const SEM_VIGIA = ['Achados Futrica Casa/Cozinha G1', 'Criação cupons achados', 'Achados Futrica Feminino G1',
  'Achados Futrica Masculino G1', 'Achados Futrica Mercado/Bebidas G1'].map(x => x.normalize('NFC').trim().toLowerCase());
const dispensado = g => SEM_VIGIA.includes(String((g && g.subject) || '').normalize('NFC').trim().toLowerCase());
async function conferirGrupos() {
  if (conferindo || estado.admin !== 'conectado' || !VIGIAS.some(n => estado[n] === 'conectado')) return;
  conferindo = true; // as duas conexoes pedem a conferencia juntas: faz uma so (senao o aviso sai dobrado)
  try {
    const ga = await S.admin.groupFetchAllParticipating();
    Object.values(ga).forEach(aprenderDoGrupo); anotarVigiados(ga);
    const meusGrupos = Object.keys(ga).filter(j => souAdmin(ga[j]));
    for (const n of VIGIAS) {
    if (estado[n] !== 'conectado') continue;
    const gv = await S[n].groupFetchAllParticipating();
    const faltam = meusGrupos.filter(j => !gv[j] && !dispensado(ga[j])).map(j => ga[j].subject);
    // chip vigia como admin nao enxerga o golpe (o WhatsApp esconde dos admins)
    const cegos = meusGrupos.filter(j => gv[j] && !dispensado(ga[j]) && !ocupado.has(j) && !pendentes[j] && ((participanteNoGrupo(ga[j], idsDe(n)) || {}).admin)).map(j => ga[j].subject);
    const chaveCego = cegos.sort().join('|');
    if (chaveCego && chaveCego !== ultimoCego[n]) await avisar('⚠️ Vigia: o chip vigia (+' + CFG[n] + ') esta como ADMIN nestes grupos e assim NAO enxerga o golpe:\n• ' + cegos.join('\n• ') + '\nTire o admin dele (deixe como membro comum).');
    ultimoCego[n] = chaveCego;
    const chave = faltam.sort().join('|');
    if (chave && chave !== ultimaConferencia[n]) await avisar('⚠️ Vigia: o chip vigia (+' + CFG[n] + ') NAO esta nestes grupos, entao golpe neles nao e visto:\n• ' + faltam.join('\n• ') + '\nAdicione o chip como membro comum.');
    ultimaConferencia[n] = chave;
    }
  } catch (e) { log.warn({ err: String(e) }, 'conferir grupos'); }
  finally { conferindo = false; }
}
setInterval(conferirGrupos, 3600000);

// ---------- aviso de queda: 1 aviso por queda (depois de 3 min) e 1 quando volta ----------
const queda = { admin: { desde: Date.now(), avisou: false }, vigia: { desde: Date.now(), avisou: false }, vigia2: { desde: Date.now(), avisou: false } };
setInterval(() => {
  for (const nome of ['admin', ...VIGIAS]) {
    if (nome === 'vigia' && pausado) continue;
    const q = queda[nome];
    if (estado[nome] === 'conectado') { if (q.avisou) avisar('✅ Vigia: o numero ' + rotulo(nome) + ' voltou.'); q.avisou = false; q.desde = Date.now(); continue; }
    // travou sem avisar que caiu: derruba e liga de novo
    if (!agendado[nome] && !tentando[nome] && !/^(aguardando|esperando)/.test(estado[nome]) && Date.now() - (nascimento[nome] || 0) > 300000) {
      nascimento[nome] = Date.now(); const velho = S[nome]; S[nome] = null; try { velho && velho.end(new Error('travado')); } catch (e) {}
      log.warn(nome + ' travado: ligando de novo'); reconectar(nome, CFG[nome]);
    }
    if (!q.avisou && Date.now() - q.desde > 180000) { q.avisou = true; avisar('⚠️ Vigia: o numero ' + rotulo(nome) + ' esta sem conexao ha 3 min (' + estado[nome] + '). ' + (ehVigia(nome) ? (outroVigiando(nome) ? 'O outro chip continua vigiando.' : 'Golpe NAO esta sendo visto.') : 'Golpe NAO sera apagado.')); }
  }
}, 30000);
setInterval(rebaixarPendentes, 60000);

// ---------- painel simples (Railway usa para saber se esta vivo) ----------
http.createServer((req, res) => {
  res.writeHead(200, { 'content-type': 'application/json; charset=utf-8' });
  res.end(JSON.stringify({ ...estado, modo: CFG.modo, lista_negra: lista.length }));
}).listen(process.env.PORT || 8080);

(async () => {
  if (!CFG.vigia || !CFG.admin) log.warn('Faltam VIGIA_NUMERO e/ou ADMIN_NUMERO');
  log.info({ lista: lista.join(' ') }, 'lista negra atual'); // para conferir se ha inocente nela
  log.info('Vigia ligado (modo ' + CFG.modo + ')'); // 29/12: sem aviso no Telegram a cada reinicio
  await ligar('admin', CFG.admin);
  // 29/12: VIGIA_PAUSADO=1 deixa o chip vigia desligado (sem pedir codigo) ate o dono pedir
  if (pausado) log.info('chip vigia pausado (VIGIA_PAUSADO=1)');
  else await ligar('vigia', CFG.vigia);
  if (ativo2) await ligar('vigia2', CFG.vigia2);
})();
process.on('unhandledRejection', e => log.error({ err: String(e) }, 'erro'));
process.on('uncaughtException', e => log.error({ err: String(e && e.stack || e) }, 'erro nao tratado'));
// 29/12: quando o Railway troca de versao ele manda SIGTERM. Sai limpo (codigo 0) para nao contar como "crash".
for (const sinal of ['SIGTERM', 'SIGINT']) process.on(sinal, () => {
  if (saindo) return; saindo = true;
  log.info('encerrando (' + sinal + ')');
  if (gravarResolv) salvarResolvidas();
  try { if (S.admin) S.admin.ws && S.admin.ws.close(); } catch (e) {}
  for (const n of VIGIAS) try { if (S[n]) S[n].ws && S[n].ws.close(); } catch (e) {}
  setTimeout(() => process.exit(0), 800);
});
