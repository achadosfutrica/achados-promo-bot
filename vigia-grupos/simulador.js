// simulador: troca a biblioteca do WhatsApp e o Telegram por versoes falsas; tempo 100x mais rapido
const Module=require('module'),fs=require('fs'),path=require('path'),os=require('os'),EE=require('events'),assert=require('assert');
const DIR=process.argv[2], cenario=process.argv[3];
const V=100, st=setTimeout, si=setInterval; global.setTimeout=(f,ms,...a)=>st(f,(ms||0)/V,...a); global.setInterval=(f,ms,...a)=>si(f,ms/V,...a);
const real=Date.now.bind(Date), t0=real(); Date.now=()=>t0+(real()-t0)*V; const zz=ms=>new Promise(r=>st(r,ms/V));
const data=fs.mkdtempSync(os.tmpdir()+'/vig'); 
Object.assign(process.env,{DATA_DIR:data,VIGIA_NUMERO:'551731550050',ADMIN_NUMERO:'5517981122524',MEUS_NUMEROS:'5517997923666',TG_TOKEN:'SEGREDO',TG_CHAT:'1',MODO:'ativo',VIGIA_QR:'1',LOG_LEVEL:'error',PORT:'0'});
const DOIS=cenario.startsWith('dois_'); if(!DOIS)process.env.VIGIA2_ATIVO='0'; // nos outros cenarios o 0051 fica desligado
const NUM={admin:'5517981122524',vigia:'551731550050',vigia2:'551731550051'};
const tg=[]; global.fetch=async(u,o)=>{ await new Promise(r=>st(r,8)); tg.push(o.body instanceof FormData?'FOTO '+o.body.get('caption').slice(0,30):JSON.parse(o.body).text); return {ok:true,status:200,json:async()=>({})}; };
const pn=n=>n+'@s.whatsapp.net', G='1@g.us', G2='2@g.us';
const mk=(n,lid,admin)=>({id:lid+'@lid',jid:pn(n),lid:lid+'@lid',admin:admin||null});
const W={grupos:{},op:[],recusa:{},socks:{admin:[],vigia:[],vigia2:[]},paired:{admin:true,vigia:true,vigia2:cenario!=='dois_semSessao'},falhaConectar:0};
const novo=()=>({subject:'Grupo',announce:true,participants:[mk('5517981122524','209856967528690','superadmin'),mk('551731550050','777',null),mk('5521999','555',null),mk('5531888','666',null),mk('5517997923666','888',null),...(DOIS?[mk('551731550051','778',null)]:[])]});
W.grupos[G]=novo(); W.grupos[G2]=novo();
const mudancas=(jid,quem,acao)=>{const g=W.grupos[jid],q=quem[0];W.op.push([acao,jid,q]);if(W.recusa[acao]>0){W.recusa[acao]--;return[{status:'403',jid:q}];}
  const p=g.participants.find(x=>x.id===q||x.jid===q);if(!p)return[{status:'404',jid:q}];
  if(acao==='remove')g.participants=g.participants.filter(x=>x!==p);if(acao==='promote')p.admin='admin';if(acao==='demote')p.admin=null;return[{status:'200',jid:q}];};
const fake={default(cfg){ if(W.falhaConectar>0){W.falhaConectar--;throw new Error('rede');}
  const nome=cfg.auth.nome; const s={ev:new EE(),ws:new EE(),nome,vivo:true}; s.ev.setMaxListeners(50); W.socks[nome].push(s);
  s.user=cfg.auth.creds.me; s.end=()=>{};
  const viva=()=>{if(!s.vivo)throw new Error('Connection Closed');};
  s.groupMetadata=async j=>{viva();return JSON.parse(JSON.stringify(W.grupos[j]));}; s.groupFetchAllParticipating=async()=>{viva();return JSON.parse(JSON.stringify(W.grupos));};
  s.groupParticipantsUpdate=async(j,q,a)=>{viva();await zz(300);return mudancas(j,q,a);};
  s.sendMessage=async(j,c)=>{viva();const eu=W.grupos[j].participants.find(x=>x.jid===pn(NUM[nome]));W.op.push([c.delete?'delete':'texto',j,c.delete?c.delete.id:'',nome,!!eu.admin]);};
  s.updateBlockStatus=async(j,a)=>{viva();W.op.push([a,'',j]);if(W.blockFalha)throw new Error('bad-request');}; s.fetchBlocklist=async()=>{W.op.push(['lerbloq','','']);return W.bloq||[];};
  s.requestPairingCode=async n=>{W.op.push(['codigo','',n]);return 'ABCD1234';};
  st(()=>{ if(W.paired[nome]) s.ev.emit('connection.update',{connection:'open'}); else s.ev.emit('connection.update',{qr:'QRDATA'}); },5);
  s.cai=(c)=>{s.vivo=false;s.ev.emit('connection.update',{connection:'close',lastDisconnect:{error:{output:{statusCode:c}}}});}; return s; },
 useMultiFileAuthState:async p=>{fs.mkdirSync(p,{recursive:true});const nome=p.includes('sessao_admin')?'admin':p.endsWith('sessao_vigia_v2')?'vigia2':'vigia';W.pasta=W.pasta||{};W.pasta[nome]=p;const f=path.join(p,'creds.json');
   let creds; try{creds=JSON.parse(fs.readFileSync(f));}catch(e){creds=W.paired[nome]?{registered:nome==='admin',account:{a:1},me:{id:pn(NUM[nome]+':7'),lid:nome==='admin'?'209856967528690:7@lid':undefined}}:{registered:false};fs.writeFileSync(f,JSON.stringify(creds));}
   return{state:{creds,nome},saveCreds:async()=>fs.writeFileSync(f,JSON.stringify(creds))};},
 DisconnectReason:{loggedOut:401,restartRequired:515,connectionReplaced:440},fetchLatestBaileysVersion:async()=>({version:[2,3000,1]}),Browsers:{macOS:()=>[]}};
const old=Module._load; Module._load=function(r,...a){return r==='@whiskeysockets/baileys'?fake:old.call(this,r,...a);};
const msg=(id,lid,m,x)=>Object.assign({key:{remoteJid:G,id,participant:lid+'@lid',participantPn:undefined},message:m},x||{});
const vig=()=>W.socks.vigia.at(-1), adm=()=>W.socks.admin.at(-1); const envia=(...l)=>vig().ev.emit('messages.upsert',{messages:l,type:'notify'});
const ops=k=>W.op.filter(o=>o[0]===k); const txt={extendedTextMessage:{text:'BUG clique'}}; const golpes=()=>tg.filter(x=>x.includes('GOLPE DETECTADO'));
const env=(id,lid,type,o)=>vig().ws.emit('CB:message',{attrs:Object.assign({id,from:G,type,participant:lid+'@lid'},o||{}),content:[{tag:'enc',attrs:{type:'skmsg'}}]});
const G9='9@g.us', envAdm=(id,lid,g)=>adm().ws.emit('CB:message',{attrs:{id,from:g||G,type:'text',participant:lid+'@lid'},content:[{tag:'enc',attrs:{type:'skmsg'}}]});
const vig2=()=>W.socks.vigia2.at(-1), envia2=(...l)=>vig2().ev.emit('messages.upsert',{messages:l,type:'notify'}), comum=l=>W.grupos[G].participants.find(p=>p.lid===l+'@lid').admin===null;
const C={
 async desligado(){assert.equal(W.socks.vigia2.length,0);assert.ok(!('vigia2' in W.pasta));vig().cai(428);await zz(1500000);assert.equal(W.socks.vigia2.length,0);assert.equal(tg.length,0,tg.join('|'));},
 async dois_so2Viu(){envia2(msg('A','555',txt));await zz(40000);assert.deepEqual(ops('delete').map(o=>[o[2],o[3],o[4]]),[['A','vigia2',true]]);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='555@lid'));assert.ok(comum('778')&&comum('777'));assert.equal(golpes().length,1);},
 async dois_so1Viu(){envia(msg('A','555',txt));await zz(40000);assert.deepEqual(ops('delete').map(o=>[o[2],o[3],o[4]]),[['A','vigia',true]]);assert.equal(golpes().length,1);assert.ok(comum('778')&&comum('777'));},
 async dois_osDoisViram(){envia(msg('A','555',txt));envia2(msg('A','555',txt));await zz(500);envia2(msg('B','555',txt));envia(msg('B','555',txt));await zz(60000);assert.deepEqual(ops('delete').map(o=>o[2]).sort(),['A','B']);assert.ok(ops('delete').every(o=>o[4]));assert.equal(golpes().length,1);assert.ok(comum('778')&&comum('777'));},
 async dois_umFechado(){envia(msg('A','555',null,{messageStubType:2}));await zz(500);envia2(msg('A','555',txt));await zz(140000);assert.equal(ops('delete').length,1);assert.equal(golpes().length,1);assert.ok(!tg.some(x=>x.includes('Possivel')));},
 async dois_cai1(){W.falhaConectar=9999;vig().cai(408);await zz(400000);const a=tg.filter(x=>x.includes('sem conexao'));assert.equal(a.length,1);assert.ok(a[0].includes('outro chip continua'),a[0]);envia2(msg('A','555',txt));await zz(60000);assert.deepEqual(ops('delete').map(o=>[o[3],o[4]]),[['vigia2',true]]);assert.equal(golpes().length,1);},
 async dois_inocentes(){envia2(msg('M','777',txt),msg('N','778',txt),msg('O','209856967528690',txt),msg('P','888',txt),msg('R','555',{reactionMessage:{}}));envia(msg('N2','778',txt));await zz(150000);assert.equal(ops('remove').length+ops('delete').length+ops('block').length,0,JSON.stringify(W.op));assert.equal(tg.length,0,tg.join('|'));},
 async dois_semSessao(){await zz(900000);assert.equal(tg.length,1,tg.join('|'));assert.ok(tg[0].includes('nao vale mais'));assert.equal(ops('codigo').length,0);assert.equal(W.socks.vigia2.length,0);envia(msg('A','555',txt));await zz(40000);assert.equal(ops('delete').length,1);},
 async dois_cego2(){W.grupos[G].participants.find(p=>p.lid==='778@lid').admin='admin';await zz(3700000);assert.equal(tg.filter(x=>x.includes('como ADMIN')&&x.includes('551731550051')).length,1,tg.join('|'));assert.equal(tg.length,1);},
 async outrosGrupos(){W.grupos[G9]={subject:'Familia',announce:true,participants:[mk('5511','901','admin'),mk('5522','902'),mk('5517981122524','209856967528690')]};adm().ev.emit('group-participants.update',{id:G9,action:'add',participants:['902@lid']});envAdm('Z','902',G9);adm().ev.emit('messages.upsert',{type:'notify',messages:[{key:{remoteJid:G9,id:'Z2',participant:'902@lid'},message:txt}]});await zz(140000);assert.equal(ops('remove').length+ops('delete').length+ops('block').length,0);assert.equal(tg.length,0);},
 async soAdminViu(){adm().ev.emit('messages.upsert',{type:'notify',messages:[msg('A','555',txt)]});await zz(40000);assert.deepEqual(ops('delete').map(o=>[o[2],o[3],o[4]]),[['A','vigia',true]]);assert.equal(golpes().length,1);},
 async doisViram(){adm().ev.emit('messages.upsert',{type:'notify',messages:[msg('A','555',txt)]});envAdm('A','555');env('A','555','text');envia(msg('A','555',txt));await zz(60000);assert.equal(ops('delete').length,1);assert.equal(golpes().length,1);},
 async descartada(){vig().ev.emit('group-participants.update',{id:G,action:'add',participants:['555@lid']});env('A','555','text');await zz(40000);assert.deepEqual(ops('delete').map(o=>[o[2],o[3],o[4]]),[['A','vigia',true]]);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='555@lid'));assert.equal(golpes().length,1);},
 async descartadaAntigo(){env('A','555','media');await zz(130000);assert.equal(ops('remove').length+ops('delete').length,0);assert.equal(tg.filter(x=>x.includes('Possivel golpe')).length,1);},
 async envelopeNormal(){env('A','555','text');envia(msg('A','555',txt));await zz(140000);assert.equal(ops('delete').length,1);assert.equal(golpes().length,1);assert.equal(tg.length,1+tg.filter(x=>x.includes('Vigia: removi')).length,tg.join('|'));},
 async envelopeInocente(){vig().ev.emit('group-participants.update',{id:G,action:'add',participants:['555@lid']});env('R','555','reaction');env('E','555','text',{edit:'7'});env('M','888','text');env('O','209856967528690','text');await zz(140000);assert.equal(ops('remove').length+ops('delete').length+ops('block').length,0);assert.equal(tg.length,0,tg.join('|'));},
 async golpe(){envia(msg('A','555',txt));await zz(30000);assert.deepEqual(ops('delete').map(o=>[o[2],o[3],o[4]]),[['A','vigia',true]]);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='555@lid'));assert.ok(!W.grupos[G2].participants.some(p=>p.lid==='555@lid'),'outro grupo');assert.equal(W.grupos[G].participants.find(p=>p.lid==='777@lid').admin,null);assert.equal(golpes().length,1);assert.equal(ops('texto').length,1);},
 async rajada(){envia(msg('A','555',txt),msg('B','555',txt));await zz(700);envia(msg('C','555',txt));await zz(6000);envia(msg('D','555',txt));await zz(40000);assert.deepEqual(ops('delete').filter(o=>o[4]).map(o=>o[2]).sort(),['A','B','C','D']);assert.equal(W.grupos[G].participants.find(p=>p.lid==='777@lid').admin,null);},
 async doisGolpistas(){envia(msg('A','555',txt),msg('B','666',txt));await zz(40000);assert.deepEqual(ops('delete').filter(o=>o[4]).map(o=>o[2]).sort(),['A','B']);assert.equal(W.grupos[G].participants.length,3);},
 async meiaAberta(){const k={senderKeyDistributionMessage:{}};envia(msg('A','555',k,{messageStubType:2}));await zz(5000);assert.equal(ops('delete').length,0);envia(msg('A','555',{...k,...txt}));await zz(30000);assert.equal(ops('delete').length,1);},
 async abreTarde(){envia(msg('A','555',null,{messageStubType:2}));await zz(120000);assert.equal(ops('remove').length,0);assert.ok(tg.some(x=>x.includes('Possivel golpe')));envia(msg('A','555',txt));await zz(30000);assert.equal(ops('delete').length,1);},
 async inocentes(){const no=(id,type,meta)=>vig().ws.emit('CB:message',{attrs:{id,from:G,type},content:meta?[{tag:'meta',attrs:{polltype:'vote'}}]:[]});
   vig().ev.emit('group-participants.update',{id:G,action:'add',participants:['555@lid']});no('R','reaction');no('V','poll',true);
   envia(msg('R','555',null,{messageStubType:2}),msg('V','555',null,{messageStubType:2}),msg('R2','555',{reactionMessage:{}}),msg('M','888',txt),msg('N','777',txt),msg('O','209856967528690',txt),msg('K','555',{senderKeyDistributionMessage:{}}));await zz(150000);
   assert.equal(ops('remove').length+ops('delete').length+ops('block').length,0,JSON.stringify(W.op));assert.equal(golpes().length,0);},
 async recente(){vig().ev.emit('group-participants.update',{id:G,action:'add',participants:['555@lid']});vig().ws.emit('CB:message',{attrs:{id:'A',from:G,type:'text'},content:[]});envia(msg('A','555',null,{messageStubType:2}));await zz(30000);assert.ok(ops('remove').length>=1);},
 async recusas(){W.recusa={demote:5,remove:9};W.blockFalha=true;envia(msg('A','555',txt));await zz(25000);const g=golpes()[0];assert.ok(/NAO consegui remover/.test(g)&&/nao aceitou o bloqueio/.test(g)&&/ainda nao tirei o admin/.test(g),g);await zz(400000);assert.equal(W.grupos[G].participants.find(p=>p.lid==='777@lid').admin,null,'rebaixou depois');},
 async quedaVigia(){vig().cai(428);await zz(20000);assert.equal(W.socks.vigia.length,2);assert.ok(!tg.length);W.paired.vigia='x';},
 async quedaLonga(){W.falhaConectar=9999;vig().cai(408);await zz(1500000);assert.equal(tg.filter(x=>x.includes('sem conexao')).length,1);W.falhaConectar=0;await zz(100000);assert.equal(tg.filter(x=>x.includes('voltou')).length,1);assert.equal(tg.length,2);},
 async deslogado(){const f=vig;W.paired.vigia=true;f().cai(401);await zz(8000);assert.equal(W.socks.vigia.length,2,'confirma antes');assert.ok(!tg.length);
   vig().ev.removeAllListeners;W.paired.vigia=false;const s=vig();await zz(100);s.cai(401);await zz(200);},
 async deslogado2(){W.paired.vigia=false;W.mudo=true;vig().cai(401);await zz(6000);vig().cai(401);await zz(100000);assert.equal(tg.filter(x=>x.includes('foi desconectado')).length,1,tg.join('|'));assert.equal(tg.filter(x=>x.startsWith('FOTO')).length,1);vig().cai(408);await zz(900000);assert.equal(tg.filter(x=>x.startsWith('FOTO')).length,1);assert.equal(tg.length,2,tg.join('|'));assert.ok(fs.existsSync(W.pasta.vigia+'_perdida'));},
 async adminFora(){adm().cai(428);W.falhaConectar=3;envia(msg('A','555',txt));await zz(90000);assert.equal(ops('delete').length,1);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='555@lid'));},
 async listaNegra(){W.grupos[G].participants.push(mk('573011373892','991'),mk('5512981623289','992'));adm().ev.emit('group-participants.update',{id:G,action:'add',participants:['991@lid']});await zz(5000);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='991@lid'));await zz(20*60000);await zz(20*60000);assert.ok(!W.grupos[G].participants.some(p=>p.lid==='992@lid'));},
 async chaveCortada(){fs.writeFileSync(path.join(W.pasta.vigia,'creds.json'),'{"acc');vig().cai(428);await zz(20000);assert.ok(JSON.parse(fs.readFileSync(path.join(W.pasta.vigia,'creds.json'))).account);},
 async cego(){W.grupos[G].participants.find(p=>p.lid==='777@lid').admin='admin';W.grupos['3@g.us']={subject:'Sem chip',announce:true,participants:[mk('5517981122524','209856967528690','admin')]};
   const g3=W.grupos['3@g.us'];W.grupos[G2].subject='Achados Futrica Feminino G1';W.grupos[G2].participants.find(p=>p.lid==='777@lid').admin='admin';W.grupos['4@g.us']={subject:'Criação cupons achados',announce:true,participants:[mk('5517981122524','209856967528690','admin')]};vig().groupFetchAllParticipating=async()=>({[G]:W.grupos[G],[G2]:W.grupos[G2]});await zz(3700000);assert.equal(tg.filter(x=>x.includes('como ADMIN')).length,1);assert.equal(tg.filter(x=>x.includes('Sem chip')).length,1);assert.ok(!tg.some(x=>x.includes('Criação')||x.includes('Feminino')),'dispensado');}
};
(async()=>{ require(path.join(DIR,'index.js')); await zz(30000); if(!['cego','dois_semSessao'].includes(cenario))assert.equal(tg.length,0,'aviso a toa: '+tg.join('|')); 
 try{await C[cenario]();console.log('OK    ',cenario);process.exit(0);}catch(e){console.log('FALHOU',cenario,'-',String(e.message).split('\n')[0].slice(0,220));process.exit(1);} })();
