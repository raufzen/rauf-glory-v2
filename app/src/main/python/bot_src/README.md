# RAUF BR RANK GLORY V2

RAUF Guild Glory (BR Rank Glory) bot.

Free Fire BR Rank Glory bot — Python asyncio terminal wizard + local web dashboard.

Brand: **RAUF** / **RAUFZEN** / **@rauf02**
Telegram: **https://t.me/buildwithrauf**

---

## Features

- **10 countries:** IND, BD, PK, ME, ID, TH, VN, SG, US, GB (India, Bangladesh, Pakistan first).
- **On-demand accounts:** no pre-generated pool. Choose country + count and the bot creates fresh accounts for that run.
- **RAUFZEN naming:** all generated accounts use `RAUFZEN_...`.
- **Fixed bio:** `CREATE BY RAUFZEN | RAUF | TG: @buildwithrauf`.
- **RAUF branding:** board/bot name is RAUF BOT / RAUF BR RANK GLORY. No old YASH/ZX24 branding.
- **Glory:** 5 – 10,000 per vote/match, no 1,500/1,000 cap, per-country + per-user tracking.
- **Guild:** default India guild `3057581972`; `0` to skip.
- **Web dashboard:** `http://127.0.0.1:20000/dashboard` (or `/`).
- **Termux friendly.**

> Region server IPs/versions for non-BD/IND regions are configured as best-effort values. Garena may change live servers; update the per-region table if a region fails.

---

## Live test status (2026-12-12)

- 4 IND accounts created successfully with `RAUFZEN_` names.
- Bio, banner and Homer applied to all accounts.
- Guild join verified with native `RequestJoinClan`: 4/4 requests sent.
- Duplicate join returns `BR_CLAN_SAME_CLAN_REQUEST` and is treated as already sent.
- Guest login fixed to the live GOP endpoint (`ffmconnect.../api/v2/oauth/guest/token:grant`).
- BR bot boot verified live: login, squad create, invite and accept all working.
- If a guild returns `BR_CLAN_ACCOUNT_LEVEL_NOT_ENOUGH`, the guild has a minimum level requirement; use a higher-level account or another guild.

---

## War Mode (schedule + glory focus)

Wizard ke last mein:

- **War window** — `1` = always, `2` = time set karo (`HH:MM-HH:MM`). Bots sirf isi time ke beech chalenge.
- **Glory idle stop** — itne minute tak glory na mile to bots auto-stop (default 30, `0` = never).

> Garena ka live clan-war status bot detect nahi kar sakta (uske liye alag clan-server protocol chahiye). Isliye war time aap set karte ho.

---

## Requirements

- Python 3.10+ (tested with 3.13/3.14)
- Termux (Android) or Linux
- Internet connection

Install dependencies:

```bash
pip install -r requirements.txt
```

---

## Run on Termux

```bash
# 1. Go to the folder where you extracted this project
cd ~/storage/downloads/RAUF_GUILD_BOT_NEW
# If the folder name is different, cd into the folder that has app.py

# 2. Install dependencies (first time only)
pip install -r requirements.txt

# 3. Start the bot
python3 app.py
```

The terminal wizard asks:

1. **Launch mode** — 4 accounts, 8 accounts, custom count (1–50), or debug load.
2. **Server region** — all 10 countries.
3. **Guild ID** — press Enter for `3057581972`, or `0` to skip.

After it starts, open the dashboard in your phone browser:

```text
http://127.0.0.1:20000
```

---

## Dashboard

- `/` or `/dashboard` — country cards, glory totals, account count, live status.
- `/api/ping` — health check.
- `/api/state` — accounts / status.
- `/api/progress` — creation progress.
- `/api/glory_status` — glory totals for all 10 countries.
- `POST /api/create_team` — JSON: `{"region":"IND","clan_id":"3057581972","count":4}`.

---

## Files

| File | Purpose |
|---|---|
| `app.py` | Terminal wizard, web server, dashboard APIs, glory system, branding |
| `br_engine.py` | BR match engine, account loop, guild join, glory on match end |
| `guest_generator.py` | Guest account generator (bio + RAUFZEN naming) |
| `auto_deps.py` | Dependency bootstrap |
| `homor_rudp.py` | Homer/pet UDP helper |
| `*_pb2.py` | Protobuf definitions |
| `accounts.json` | Per-run accounts (starts empty) |
| `glory.json` | Glory totals (per country/user/history) |
| `templates/` | Dashboard / login / admin pages |
| `requirements.txt` | Python dependencies |

---

## Feature checklist (feature → where it is implemented)

| Requested feature | Implemented in |
|---|---|
| 10-country list, IND/BD/PK first | `app.py` → `COUNTRIES` |
| Country selection menu | `app.py` → `_mini_terminal_wizard()` |
| Country selection API | `app.py` → `api_select_country()` |
| On-demand account generation | `app.py` → `_mini_terminal_wizard()`, `_mini_register_one()`, `create_four_accounts()` |
| No pre-generated pool | `accounts.json` starts `[]`; wizard always creates fresh unless Debug/load |
| RAUFZEN account names | `app.py` → `_mini_make_name()`, `create_four_accounts()`; `guest_generator.py` → `generate_random_name()` |
| Fixed bio | `app.py` → `_MINI_AUTO_BIO`, `_mini_auto_bio()`; `guest_generator.py` → account record `bio` |
| RAUF board/bot branding | `app.py` → `_mini_banner()`, `_mini_ask()`, `serve_*()`; `templates/dashboard.html` |
| Glory 5–10,000, no cap | `app.py` → `GLORY_VOTE_MIN/MAX`, `GLORY_CAP`, `add_glory()`; `br_engine.py` → `add_glory()` |
| Per-country / per-user glory | `app.py` → `_country_glory`, `_user_glory`, `_vote_history`; `api_glory_status()` |
| Glory vote API | `app.py` → `api_glory_vote()` |
| Default guild `3057581972` | `app.py` → `_mini_terminal_wizard()`, `api_create_team()` |
| Guild join | `app.py` → `_mini_join_async()`, `join_clan()`; `br_engine.py` → native `RequestJoinClan` (region host from JWT/server_url) |
| Stable retries | `app.py` → `_mini_register_one()`, `_mini_join_async()`; `br_engine.py` → `account_loop_guest()` |
| Dashboard shows all 10 countries | `templates/dashboard.html` + `api_glory_status()` |
| Termux instructions | this README |

---

## Troubleshooting

- **ZIP extracts to a folder without `app.py`:** `cd` into the folder that contains `app.py` before running.
- **Old bot starts:** stop old Python processes, delete `__pycache__`, then run the new folder directly:
  ```bash
  pkill -f "python3 app.py"
  find . -type d -name __pycache__ -exec rm -rf {} +
  python3 app.py
  ```
- **Port already in use:** change `WEB_PORT` in `app.py`.
- **Guild join fails:** verify the guild ID and region; the join service can be rate-limited.
- **Account generation rate-limited:** wait a few minutes and retry.

---

## Notes

- Use this only with accounts/guilds you own or are authorized to manage.
- Live Garena endpoints and versions can change; if a region stops working, update its server/version entry in `app.py` (`COUNTRIES`, `country_server_ips`, `_MINI_LANG_MAP`, `_MINI_ALIASES`).
