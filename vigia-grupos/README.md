# Vigia dos grupos (Achados Futrica)

Apaga na hora mensagem postada por quem NÃO é admin nos grupos "somente admins", remove a pessoa, bloqueia,
põe na lista negra (e tira de todos os outros grupos) e avisa no Telegram. Denunciar continua manual.

- VIGIA = chip reserva, membro comum dos grupos (enxerga o golpe que o WhatsApp esconde dos admins)
- ADMIN = número admin, ligado como "aparelho conectado" (não desconecta o celular nem o Divulgador)

Variáveis no Railway: `VIGIA_NUMERO`, `ADMIN_NUMERO`, `MEUS_NUMEROS` (outros números seus, separados por vírgula),
`TG_TOKEN`, `TG_CHAT`, `MODO` (`ativo` ou `teste`), `DATA_DIR=/data` (volume).
Painel: abrir o endereço público do serviço mostra o estado em JSON.
