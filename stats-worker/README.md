# Jellyarr stats worker

Anonymous usage statistics (Cloudflare Worker + D1, free tier). Receives `POST /p` from the app every 5 minutes.

```
cd stats-worker
npx wrangler login
npx wrangler d1 create jellyarr-stats        # copy database_id into wrangler.toml
npx wrangler d1 execute jellyarr-stats --remote --file=schema.sql
npx wrangler secret put ADMIN_KEY            # choose a long random key
npx wrangler deploy
```
Then add the custom domain `stats.jellyarr.medram.win` (Workers → jellyarr-stats → Settings → Domains), or change
`ENDPOINT` in `AppStats.java` to the `*.workers.dev` address.

Dashboard: `https://stats.jellyarr.medram.win/dashboard?key=<ADMIN_KEY>` (JSON at `/stats?key=...`).
