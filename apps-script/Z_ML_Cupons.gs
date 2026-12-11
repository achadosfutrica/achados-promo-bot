/*****************************************************************
 Z_ML_Cupons.gs (11/12) — ARQUIVO NOVO do @AchadosFutricaBot. Não altera nenhuma função existente.
 Quando um cupom do Mercado Livre é gerado, pede para a nuvem (GitHub Actions, workflow ml-cupons)
 colar o código na conta ML do Oscar. Se a nuvem não conseguir, ela mesma avisa no Telegram:
 "⚠️ Não consegui adicionar o cupom XXX no ML – motivo".

 Fica DESLIGADO até existir a propriedade ML_NUVEM_TOKEN (token do GitHub) E ML_NUVEM_LIGADO = 1.
 Comandos (só o administrador):
   /mlnuvem             → status + teste SÓ LEITURA (confere login e campo do cupom, não adiciona nada)
   /mlnuvem ligar|desligar
   /mlcupom CODIGO      → adiciona um cupom à mão (teste com cupom real)
   /mllink LINK1 LINK2  → gera seus links de afiliado ML e manda aqui
 Desfazer: apague este arquivo e publique nova versão (ou /mlnuvem desligar).
*****************************************************************/
var MLN_REPO = 'achadosfutrica/achados-promo-bot';

function mlnLigado_() { return !!String(prop('ML_NUVEM_TOKEN') || '').trim() && prop('ML_NUVEM_LIGADO') === '1'; }

// Chama o workflow. Nunca lança erro (nunca pode travar a geração do cupom). Devolve '' ou o motivo da falha.
function mlnDisparar_(tipo, modo, itens) {
  try {
    var tok = String(prop('ML_NUVEM_TOKEN') || '').trim();
    if (!tok) return 'falta a propriedade ML_NUVEM_TOKEN';
    var r = UrlFetchApp.fetch('https://api.github.com/repos/' + MLN_REPO + '/dispatches', {
      method: 'post', muteHttpExceptions: true, contentType: 'application/json',
      headers: { Authorization: 'Bearer ' + tok, Accept: 'application/vnd.github+json' },
      payload: JSON.stringify({ event_type: tipo, client_payload: { modo: modo, itens: String(itens || '').slice(0, 2000) } })
    });
    var c = r.getResponseCode();
    return c === 204 ? '' : 'GitHub respondeu HTTP ' + c;
  } catch (e) { return 'erro ao chamar o GitHub: ' + e.message; }
}

// Códigos ML já enviados (7 dias) — o mesmo cupom não vai duas vezes.
function mlnFiltrarNovos_(cods) {
  var m = {}; try { m = JSON.parse(prop('ML_NUVEM_ENVIADOS') || '{}'); } catch (e) { m = {}; }
  var lim = Date.now() - 7 * 86400000, novos = [];
  Object.keys(m).forEach(function (k) { if (m[k] < lim) delete m[k]; });
  cods.forEach(function (k) { if (!m[k] && novos.indexOf(k) < 0) { novos.push(k); m[k] = Date.now(); } });
  if (novos.length) setProp('ML_NUVEM_ENVIADOS', JSON.stringify(m));
  return novos;
}

// Embrulha cupomRegistrarGerados_ (chamada original primeiro, sem mudar nada nela).
if (typeof cupomRegistrarGerados_ === 'function' && !cupomRegistrarGerados_._mln) {
  var _mlnRegistrarOriginal = cupomRegistrarGerados_;
  cupomRegistrarGerados_ = function (r, st) {
    var out = _mlnRegistrarOriginal.apply(this, arguments);
    try {
      if (r && String(r.loja || '').toLowerCase() === 'ml' && mlnLigado_()) {
        var cods = [];
        (r.cupons || []).forEach(function (c) { (c.codigos || []).forEach(function (k) { cods.push(String(k).toUpperCase()); }); });
        var novos = mlnFiltrarNovos_(cods);
        if (novos.length) {
          var erro = mlnDisparar_('ml-cupom', 'adicionar', novos.join(' '));
          if (erro) telegramEnviar(CHAT_ADMIN(), '⚠️ Não consegui adicionar o cupom ' + esc(novos.join(', ')) + ' no ML – ' + esc(erro));
        }
      }
    } catch (e) { Logger.log('Z_ML_Cupons: ' + e); }
    return out;
  };
  cupomRegistrarGerados_._mln = true;
}

function mlnComando_(args) {
  var a = String(args || '').trim().toLowerCase();
  if (a === 'ligar') {
    if (!String(prop('ML_NUVEM_TOKEN') || '').trim()) { telegramEnviar(CHAT_ADMIN(), '⚪ Falta a propriedade <code>ML_NUVEM_TOKEN</code> no Apps Script.'); return; }
    setProp('ML_NUVEM_LIGADO', '1'); telegramEnviar(CHAT_ADMIN(), '✅ <b>ML na nuvem ligado.</b> Todo cupom ML gerado vai para a sua conta.'); return;
  }
  if (a === 'desligar') { delProp('ML_NUVEM_LIGADO'); telegramEnviar(CHAT_ADMIN(), '⏸ <b>ML na nuvem desligado.</b> Os cupons continuam sendo gerados normalmente.'); return; }
  var erro = mlnDisparar_('ml-verificar', 'verificar', '');
  telegramEnviar(CHAT_ADMIN(), '☁️ <b>ML NA NUVEM</b>\nEstado: ' + (mlnLigado_() ? '✅ ligado' : '⏸ desligado') + '\n' +
    (erro ? '❌ ' + esc(erro) : '🧪 Teste só leitura enviado. O resultado chega aqui em 1 a 2 min.') +
    '\n\n<i>/mlcupom CODIGO · /mllink LINK · /mlnuvem ligar|desligar</i>');
}
function mlnCupomManual_(args) {
  var cods = String(args || '').toUpperCase().split(/[\s,;]+/).map(function (k) { return k.replace(/[^A-Z0-9_\-]/g, ''); }).filter(function (k) { return k.length >= 3; });
  if (!cods.length) { telegramEnviar(CHAT_ADMIN(), '📝 Use: <code>/mlcupom CODIGO</code>'); return; }
  var erro = mlnDisparar_('ml-cupom', 'adicionar', cods.slice(0, 10).join(' '));
  telegramEnviar(CHAT_ADMIN(), erro ? '⚠️ Não consegui adicionar o cupom ' + esc(cods.join(', ')) + ' no ML – ' + esc(erro) : '⏳ Enviado para a nuvem: ' + esc(cods.join(', ')) + '. Resposta em 1 a 2 min.');
}
function mlnLink_(args) {
  var urls = String(args || '').match(/https?:\/\/\S+/g) || [];
  if (!urls.length) { telegramEnviar(CHAT_ADMIN(), '📝 Use: <code>/mllink LINK1 LINK2</code> (links do Mercado Livre)'); return; }
  var erro = mlnDisparar_('ml-link', 'link', urls.slice(0, 10).join(' '));
  telegramEnviar(CHAT_ADMIN(), erro ? '⚠️ Não consegui gerar os links ML – ' + esc(erro) : '⏳ Gerando seus links de afiliado ML. Chegam aqui em 1 a 2 min.');
}

if (typeof COMANDOS !== 'undefined') {
  COMANDOS.mlnuvem = function (a) { mlnComando_(a); };
  COMANDOS.mlcupom = function (a) { mlnCupomManual_(a); };
  COMANDOS.mllink = function (a) { mlnLink_(a); };
}

// Teste no editor (SÓ LEITURA, não chama a nuvem): confere se o encaixe foi feito.
function testarZMLCupons() {
  Logger.log('cupomRegistrarGerados_ embrulhado: ' + !!(cupomRegistrarGerados_ && cupomRegistrarGerados_._mln));
  Logger.log('token salvo: ' + !!String(prop('ML_NUVEM_TOKEN') || '').trim() + ' · ligado: ' + mlnLigado_());
  Logger.log('comandos: ' + (typeof COMANDOS !== 'undefined' && !!COMANDOS.mlnuvem));
}
