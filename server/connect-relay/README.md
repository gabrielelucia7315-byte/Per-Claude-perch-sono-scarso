# SimpMusic Connect relay

Piccolo server che fa da "centralino" tra i tuoi dispositivi SimpMusic Connect.
Gira gratis su Cloudflare (Workers + Durable Objects) e **non vede mai cosa ascolti**:
i messaggi sono cifrati sul dispositivo con la chiave del tuo gruppo (AES-256-GCM),
e l'id del gruppo è solo un hash di quella chiave.

## Messa online (una volta sola)

1. Crea un account gratuito su https://dash.cloudflare.com/sign-up
2. Installa Node.js 20 o più recente.
3. Da questa cartella:
   ```
   npm install
   npx wrangler login      # apre il browser per autorizzare
   npx wrangler deploy
   ```
4. Wrangler stampa un indirizzo tipo `https://simpmusic-connect-relay.<tuo-nome>.workers.dev`.
   Quell'indirizzo, con `wss://` al posto di `https://`, va nelle impostazioni di SimpMusic Connect.

## Prova in locale

```
npx wrangler dev --port 8787     # in un terminale
npm test                         # in un altro
```

## Protocollo

`GET /v1/groups/<groupId>/ws?device=<deviceId>` apre il WebSocket.
`groupId` = 64 caratteri esadecimali (SHA-256 della chiave del gruppo), `deviceId` = 1-64 caratteri `[A-Za-z0-9_-]`.

| Direzione | Messaggio |
|---|---|
| dispositivo → relay | `{"t":"msg","to":"<id>"?,"d":"<base64>"}` (senza `to` = a tutti gli altri) |
| relay → dispositivo | `{"t":"hello","you":"<id>","peers":[...],"v":1}` all'ingresso |
| | `{"t":"join","id":"<id>"}` / `{"t":"leave","id":"<id>"}` |
| | `{"t":"msg","from":"<id>","d":"<base64>"}` |
| | `{"t":"err","m":"<motivo>"}` |

Il testo `ping` riceve `pong` senza svegliare il server (keep-alive).
Limiti: 16 dispositivi per gruppo, 64 KB per messaggio. Un dispositivo che si
riconnette sostituisce la vecchia connessione senza generare un `leave`.

Il deploy parte da solo con il workflow "SimpMusic Connect relay deploy" a ogni modifica di questa cartella.
