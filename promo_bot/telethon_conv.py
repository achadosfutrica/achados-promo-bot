"""Conversa real via Telethon (conta de usuário). Só é importado quando mode != off/dry."""
import asyncio
import time

from . import saude
from . import texto as T
from .driver import (Tela, botao_confirmar_cancelamento, eh_confirmacao_cancelar, eh_pergunta_perfil, eh_resposta_cancelar,
                     escolher_perfil)


async def _clicar(botao):
    """Clica num botao do bot sem esperar para sempre (27/11). Se o bot nao confirmar o clique em 30 s,
    segue: a tela nova e conferida depois por _esperar_mudanca, que tem o seu proprio limite de tempo."""
    try:
        await asyncio.wait_for(botao.click(), timeout=30)
    except asyncio.TimeoutError:
        pass


def _tela(msg):
    botoes = []
    if msg is not None and getattr(msg, "buttons", None):
        for linha in msg.buttons:
            for b in linha:
                botoes.append(b.text)
    return Tela(getattr(msg, "message", "") or "", botoes)


class ConvTelethon:
    """Versão síncrona sobre o loop do Telethon (simples de testar e de ler)."""

    def __init__(self, client, bot_user, timeout=90, intervalo=1.5, timeout_link=150, link_destravar=None):
        self.c, self.bot, self.timeout, self.intervalo = client, bot_user, timeout, intervalo
        self.timeout_link = timeout_link
        # link de um produto JA PUBLICADO antes (sempre dá "já foi gerado" / cai na tela de revisão):
        # serve só para forçar o bot a sair de um loop de erro que não responde nem a /cancelar.
        # Quem fornece/atualiza esse link é o main.py (o próprio robô vai se mantendo com um link valido).
        self.link_destravar = link_destravar
        self.loop = client.loop
        self._ultima = None
        self.log = lambda s: None            # o Driver troca por log de verdade

    def _run(self, coro):
        return self.loop.run_until_complete(coro)

    async def _assinatura(self):
        """Última mensagem RECEBIDA do bot (ignora as nossas, senão agiríamos antes da resposta)."""
        saude.pulso()
        # 27/11: nunca espera para sempre uma leitura do Telegram (conexao quebrada travava o robo inteiro)
        msgs = await asyncio.wait_for(self.c.get_messages(self.bot, limit=8), timeout=40)
        m = next((x for x in msgs if not x.out), None)
        if m is None:
            return None, ()
        return m, (m.id, m.message, tuple(b.text for l in (m.buttons or []) for b in l), m.edit_date)

    async def _esperar_mudanca(self, antes, min_id=None, timeout=None, aceitar=None):
        """Espera a resposta do bot. min_id: só vale mensagem do bot DEPOIS da nossa (evita ler uma tela velha).
        aceitar(tela)->bool: o Divulgador responde UM pedido por vez e pode atrasar minutos; uma resposta
        atrasada de OUTRO pedido chega depois da nossa mensagem e parecia ser a nossa. Se aceitar() recusa,
        ignora essa tela e continua esperando a certa."""
        fim = time.time() + (timeout or self.timeout)
        estavel, ult = 0, None
        ignorada = None
        while time.time() < fim:
            await asyncio.sleep(self.intervalo)
            m, ass = await self._assinatura()
            if m is None or (min_id is not None and m.id <= min_id):
                continue
            if ass != antes:
                # espera estabilizar (o bot edita a mensagem em etapas)
                if ass == ult:
                    estavel += 1
                    if estavel >= 1:
                        t = _tela(m)
                        if t.carregando():      # "processando..." -> continua esperando
                            continue
                        if aceitar is not None and not aceitar(t):
                            ignorada = (t.texto or "")[:90].replace("\n", " ")
                            try:
                                self.log("  ignorei tela de outro pedido (Divulgador atrasado): %r" % ignorada)
                            except Exception:  # noqa
                                pass
                            antes, ult, estavel = ass, None, 0
                            continue
                        self._ultima = m
                        return t
                else:
                    ult, estavel = ass, 0
        if ignorada:
            raise TimeoutError("o bot nao respondeu a tempo com o produto certo em %ss (so chegaram telas de outro pedido, ultima: %r)" % (timeout or self.timeout, ignorada))
        raise TimeoutError("o bot nao respondeu em %ss" % (timeout or self.timeout))

    def enviar(self, txt, timeout=None, aceitar=None):
        async def f():
            _, antes = await self._assinatura()
            enviada = await asyncio.wait_for(self.c.send_message(self.bot, txt), timeout=40)
            return await self._esperar_mudanca(antes, min_id=getattr(enviada, "id", None), timeout=timeout, aceitar=aceitar)
        return self._run(f())

    def responder(self, txt):
        return self.enviar(txt)

    def esperar(self, timeout=20):
        """Espera a próxima mensagem do bot sem enviar nada (o bot manda 2 mensagens seguidas)."""
        async def f():
            _, antes = await self._assinatura()
            return await self._esperar_mudanca(antes, timeout=timeout)
        return self._run(f())

    def enviar_foto(self, midia):
        """Manda a foto do post original (cadastro manual: 'Qual a foto do produto?')."""
        async def f():
            _, antes = await self._assinatura()
            enviada = await asyncio.wait_for(self.c.send_file(self.bot, midia), timeout=90)
            return await self._esperar_mudanca(antes, min_id=getattr(enviada, "id", None))
        return self._run(f())

    def clicar(self, rotulo):
        async def f():
            m, antes = await self._assinatura()
            alvo = None
            for linha in ((m.buttons if m else None) or []):
                for b in linha:
                    if b.text == rotulo:
                        alvo = b
            if alvo is None:
                raise RuntimeError("botao sumiu: " + rotulo)
            await _clicar(alvo)
            return await self._esperar_mudanca(antes)
        return self._run(f())

    async def _clicar_rotulo(self, rotulo):
        """Clica no botao com esse texto na ultima tela do bot. Volta a assinatura de ANTES do clique (ou None se o botao sumiu)."""
        m, antes = await self._assinatura()
        alvo = next((b for l in ((m.buttons if m else None) or []) for b in l if b.text == rotulo), None)
        if alvo is None:
            return None
        await _clicar(alvo)
        return antes

    async def _destravar_perfil(self):
        """28/11: se a ultima tela do bot e a pergunta 'Qual perfil Awin deseja utilizar?' (ficou aberta de um pedido antigo),
        o Divulgador nao responde a mais nada, nem ao /cancelar. Escolhe 'Dafiti BR' (nunca 'Creators'); o pedido
        velho e cancelado logo depois pelo /cancelar. Retorna True se clicou."""
        m, _ = await self._assinatura()
        if m is None or not m.buttons:
            return False
        t = _tela(m)
        if not eh_pergunta_perfil(t):
            return False
        rot = escolher_perfil(t.botoes, None, estrito=False)
        if rot is None:
            return False
        try:
            self.log("  Divulgador estava preso na pergunta de perfil (%s): escolhi %r para poder cancelar o pedido antigo" % (t.botoes, rot))
        except Exception:  # noqa
            pass
        ant = await self._clicar_rotulo(rot)
        if ant is None:
            return False
        try:
            await self._esperar_mudanca(ant, timeout=25)          # tela do produto antigo
        except TimeoutError:
            pass
        return True

    async def _confirmar_cancelamento(self, timeout=15):
        """Se a ultima tela do bot e 'Tem certeza que deseja cancelar?', clica em Sim e espera a resposta.
        Retorna None (nao era confirmacao), a Tela que veio depois do clique, ou False (clicou, sem resposta a tempo)."""
        m, antes = await self._assinatura()
        if m is None or not m.buttons:
            return None
        t = _tela(m)
        if not eh_confirmacao_cancelar(t):
            return None
        rotulo = botao_confirmar_cancelamento(t.botoes)
        alvo = next((b for l in m.buttons for b in l if b.text == rotulo), None)
        if alvo is None:
            return None
        try:
            self.log("  Divulgador pediu confirmacao (%r | %s): confirmo o cancelamento" % ((t.texto or "")[:60].replace("\n", " "), t.botoes))
        except Exception:  # noqa
            pass
        await _clicar(alvo)
        try:
            return await self._esperar_mudanca(antes, timeout=timeout)
        except TimeoutError:
            return False

    def cancelar_tudo(self):
        """Fecha qualquer tela aberta do bot (Cancelar -> Sim / Nao) e ESPERA a resposta, para não atropelar o próximo produto."""
        async def f():
            await self._destravar_perfil()
            m, antes = await self._assinatura()
            if await self._confirmar_cancelamento() is not None:      # ja estava na pergunta 'Tem certeza...?': confirma
                return True
            if m and not m.buttons and "/cancelar" in (m.message or ""):
                # pergunta do cadastro manual ("Qual a foto do produto? /cancelar"): cancela por comando
                enviada = await asyncio.wait_for(self.c.send_message(self.bot, "/cancelar"), timeout=40)
                try:
                    await self._esperar_mudanca(antes, min_id=getattr(enviada, "id", None), timeout=15)
                except TimeoutError:
                    pass
                await self._confirmar_cancelamento()
                return True
            if not (m and m.buttons):
                return False
            alvo = None
            for linha in m.buttons:
                for b in linha:
                    nb = T.norm(b.text or "")
                    if "cancel" in nb or nb.strip(" ❌✖️") in ("nao", "não") or nb.startswith(("❌ nao", "nao,")):
                        alvo = alvo or b
            if alvo is None:
                return False
            await _clicar(alvo)
            try:
                await self._esperar_mudanca(antes, timeout=15)
            except TimeoutError:
                pass
            await self._confirmar_cancelamento()          # o Cancelar da tela de produto pede confirmacao
            return True
        return self._run(f())

    def zerar(self, espera=90):
        """Zera a conversa com o bot ANTES de cada produto: manda /cancelar e ESPERA a resposta DELE ao /cancelar.
        Como o Divulgador responde um pedido por vez, essa resposta so chega depois de ele terminar tudo que
        ainda devia (e atrasar minutos e comum): e uma BARREIRA - depois dela a fila esta vazia e o proximo link
        recebe a resposta dele, nao a de um link antigo. Com uma tela de produto aberta ele responde
        'Tem certeza que deseja cancelar?': confirma com Sim (sem isso a tela velha ficava presa e voltava no
        lugar de cada produto novo). Tambem fecha qualquer pergunta aberta
        (ex.: 'Qual o preço?' do produto que falhou recebia os dados do PRÓXIMO: o tênis Asics saiu por R$ 14)."""
        async def f():
            await self._destravar_perfil()              # 28/11: bot preso na pergunta de perfil Awin (Dafiti)
            await self._confirmar_cancelamento()        # se ja ha um 'Tem certeza...?' aberto, confirma antes
            _, antes = await self._assinatura()
            enviada = await asyncio.wait_for(self.c.send_message(self.bot, "/cancelar"), timeout=40)
            t0 = time.time()
            fim = t0 + espera
            # sem min_id: a confirmacao 'Tem certeza?' e uma EDICAO da tela de produto antiga (id menor que o
            # do nosso /cancelar) e seria ignorada; antes + aceita ja garantem que so conta mudanca nova.
            min_id = None
            ok = False                                     # True = o Divulgador respondeu ao /cancelar (fila limpa)
            aceita = lambda x: eh_resposta_cancelar(x) or eh_confirmacao_cancelar(x) or eh_pergunta_perfil(x)
            perfis_ok = 0
            for _ in range(4):
                restante = fim - time.time()
                if restante <= 0:
                    break
                try:
                    t = await self._esperar_mudanca(antes, min_id=min_id, timeout=restante, aceitar=aceita)
                except TimeoutError:
                    try:
                        self.log("  aviso: o Divulgador nao respondeu ao /cancelar em %ss (fila lenta)" % espera)
                    except Exception:  # noqa
                        pass
                    break
                if eh_pergunta_perfil(t):
                    # 28/11: o bot ficou preso na pergunta 'Qual perfil Awin...?' (ex.: Dafiti) e nao responde ao /cancelar
                    # enquanto ela estiver aberta: escolhe 'Dafiti BR' (o pedido e cancelado logo em seguida) e manda /cancelar de novo
                    rot = escolher_perfil(t.botoes, None, estrito=False)
                    perfis_ok += 1
                    if rot is None or perfis_ok > 2:
                        break
                    try:
                        self.log("  Divulgador preso na pergunta de perfil (%s): escolhi %r e cancelo esse pedido" % (t.botoes, rot))
                    except Exception:  # noqa
                        pass
                    ant = await self._clicar_rotulo(rot)
                    if ant is None:
                        break
                    try:
                        await self._esperar_mudanca(ant, timeout=25)      # tela do produto (ou 'Qual o preco?')
                    except TimeoutError:
                        pass
                    _, antes = await self._assinatura()
                    await asyncio.wait_for(self.c.send_message(self.bot, "/cancelar"), timeout=40)
                    fim = max(fim, time.time() + espera)
                    min_id = None
                    continue
                if eh_resposta_cancelar(t):
                    if time.time() - t0 > 12:
                        try:
                            self.log("  Divulgador demorou %ds para responder ao /cancelar (fila lenta)" % (time.time() - t0))
                        except Exception:  # noqa
                            pass
                    ok = True
                    break
                res = await self._confirmar_cancelamento(timeout=max(5, min(30, fim - time.time())))
                if res is not None and res is not False and eh_resposta_cancelar(res):
                    ok = True
                    break                                  # confirmei e ele respondeu 'Cancelado': fila limpa
                min_id = None
                _, antes = await self._assinatura()
            return ok
        try:
            ok = self._run(f())
        except Exception:  # noqa
            ok = False
        if not ok and self.link_destravar:
            # último recurso: destravar_forcado já manda o link e fecha a tela sozinho (cancelar_tudo
            # dentro dele já confirma "Sim" se for preciso); não manda /cancelar de novo depois - um bot
            # que ignora /cancelar ENQUANTO está preso no loop de erro continuaria ignorando um novo
            # /cancelar de verificação, mesmo já destravado.
            try:
                ok = self.destravar_forcado()
            except Exception:  # noqa
                ok = False
        return ok

    def destravar_forcado(self, timeout=None):
        """Último recurso, chamado só quando zerar() não conseguiu limpar a fila do jeito normal (o bot
        ficou preso sozinho num loop de erro - ex.: 'Buscando dados do produto... / Ocorreu um erro
        inesperado' se repetindo - e nem responde ao /cancelar). Manda self.link_destravar: um link de
        produto JÁ GERADO antes, que o Divulgador sempre reconhece como duplicado (ou, na pior das
        hipóteses, abre a tela de revisão de novo) - nunca cria uma promoção nova. Isso tira o bot do
        loop e ele volta a responder; aí fecha a tela com cancelar_tudo() como sempre.
        Retorna True se mandou o link e tentou fechar a tela; False se não tinha link configurado ou o
        bot nem respondeu a isso (nesse caso é mesmo um erro do servidor do Divulgador, nao da fila)."""
        if not self.link_destravar:
            return False
        timeout = timeout or self.timeout
        try:
            self.log("  zerar nao limpou a fila: mando o link de destrave (%s) para tirar o bot do loop" % self.link_destravar)
        except Exception:  # noqa
            pass
        try:
            self.enviar(self.link_destravar, timeout=timeout)
        except TimeoutError:
            try:
                self.log("  destrave: o bot nem respondeu ao link de destrave em %ss (parece erro do servidor do Divulgador, nao da fila)" % timeout)
            except Exception:  # noqa
                pass
            return False
        try:
            self.cancelar_tudo()
        except Exception:  # noqa
            pass
        return True

    def limpar(self):
        """Antes de cada produto: se ficou uma pergunta aberta (ex.: 'Deseja gerar novamente?'), fecha."""
        try:
            return self.cancelar_tudo()
        except Exception:  # noqa
            return False


def resolver_bots(client, bots, log=print):
    """Confere (uma vez) quais bots da lista existem de verdade; os que nao existem sao ignorados com aviso."""
    ok = []
    for b in bots:
        b = str(b).strip().lstrip("@")
        if not b or b in ok:
            continue
        try:
            client.get_input_entity(b)
            ok.append(b)
        except Exception as e:  # noqa
            log("aviso: bot @%s nao encontrado (%r): ignorado" % (b, e))
    return ok


class MultiConv:
    """Divide as promocoes entre VARIOS bots do Divulgador (mesma conta, mesmas configuracoes, mesmo destino).

    - cada promocao usa UM bot do comeco ao fim (limpar -> zerar -> link -> revisar -> gerar): o rodizio e
      feito por produto, entao cada bot descansa enquanto os outros trabalham e a fila dele nao acumula;
    - se o bot da vez nao responde ao /cancelar em espera_rapida s (fila lenta), troca NA HORA para o proximo
      e deixa o lento de fora por cooldown_seg (ele usa esse tempo para esvaziar a fila);
    - se todos estao lentos, espera o ultimo ate o fim (comportamento antigo)."""

    def __init__(self, convs, cooldown_seg=300, espera_rapida=30, agora=time.time):
        if not convs:
            raise ValueError("MultiConv sem bots")
        self.convs = list(convs)
        self.atual = self.convs[0]
        self._prox = 0
        self.lento_ate = {}
        self.cooldown_seg, self.espera_rapida, self._agora = cooldown_seg, espera_rapida, agora
        self._log = lambda s: None

    @property
    def log(self):
        return self._log

    @log.setter
    def log(self, f):
        self._log = f
        for c in self.convs:
            c.log = f

    @property
    def timeout_link(self):
        return self.atual.timeout_link

    @property
    def bot(self):
        return self.atual.bot

    def __getattr__(self, nome):
        # enviar / responder / clicar / esperar / enviar_foto / cancelar_tudo: vao para o bot desta promocao
        if nome in ("atual", "convs") or nome.startswith("__"):
            raise AttributeError(nome)
        return getattr(self.atual, nome)

    def _ordem(self):
        """Bots na ordem do rodizio: primeiro os que nao estao de castigo, depois os lentos (o que volta antes primeiro)."""
        n, agora = len(self.convs), self._agora()
        rot = [self.convs[(self._prox + k) % n] for k in range(n)]
        livres = [c for c in rot if self.lento_ate.get(id(c), 0) <= agora]
        lentos = sorted((c for c in rot if c not in livres), key=lambda c: self.lento_ate[id(c)])
        return livres + lentos

    def limpar(self):
        """Comeco de cada promocao: escolhe o bot da vez (rodizio) e fecha o que ficou aberto nele."""
        c = self._ordem()[0]
        self.atual = c
        self._prox = (self.convs.index(c) + 1) % len(self.convs)
        try:
            self._log("  bot desta promocao: @%s" % c.bot)
        except Exception:  # noqa
            pass
        return c.limpar()

    def zerar(self, espera=90):
        agora = self._agora()
        if self.convs and all(self.lento_ate.get(id(c), 0) > agora for c in self.convs):
            # 02/12: ja sabemos, por falha recente, que TODOS os bots estao lentos agora - nao adianta
            # esperar de novo um por um (antes gastava ate +4 min so pra redescobrir o que ja sabiamos).
            # Falha rapido; o retry de ~8 min do main.py tenta de novo, e ate la o cooldown pode acabar.
            try:
                self._log("  todos os bots ja estao em cooldown (lentos ha pouco): falho rapido, sem esperar de novo")
            except Exception:  # noqa
                pass
            return False
        outros = [c for c in self._ordem() if c is not self.atual]
        ordem = [self.atual] + outros
        for k, c in enumerate(ordem):
            ultimo = k == len(ordem) - 1
            if c is not self.atual:
                self.atual = c
                self._prox = (self.convs.index(c) + 1) % len(self.convs)      # o rodizio segue a partir do bot que assumiu
                try:
                    self._log("  trocando para o bot @%s (o anterior esta lento)" % c.bot)
                except Exception:  # noqa
                    pass
                c.limpar()
            esp = espera if ultimo else min(espera, self.espera_rapida)
            if c.zerar(espera=esp):
                self.lento_ate.pop(id(c), None)
                return True
            self.lento_ate[id(c)] = self._agora() + self.cooldown_seg
            try:
                self._log("  @%s nao respondeu ao /cancelar em %ss: fica de fora por %d min" % (c.bot, esp, self.cooldown_seg // 60))
            except Exception:  # noqa
                pass
        return False

    def marcar_falha(self, motivo=""):
        """27/11: o bot desta promocao travou/demorou (falha passageira): fica de fora por cooldown_seg e a
        PROXIMA promocao ja vai para outro bot, sem perder tempo esperando o travado."""
        c = self.atual
        self.lento_ate[id(c)] = self._agora() + self.cooldown_seg
        try:
            self._log("  @%s falhou nesta promocao (%s): fica de fora por %d min, a proxima vai para outro bot"
                      % (c.bot, (motivo or "")[:60], self.cooldown_seg // 60))
        except Exception:  # noqa
            pass

