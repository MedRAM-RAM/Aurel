# Aurel Server stats worker

Anonymous usage statistics (Cloudflare Worker + D1, free tier). Receives `POST /p` from the app every 5 minutes.

```
cd stats-worker
npx wrangler login
npx wrangler d1 create jellyarr-stats        # copy database_id into wrangler.toml
npx wrangler d1 execute jellyarr-stats --remote --file=schema.sql
npx wrangler secret put ADMIN_KEY            # choose a long random key
npx wrangler deploy
```
Then add the custom domain `aurel-stats.medram.win` (Workers → jellyarr-stats → Settings → Domains), or change
`ENDPOINT` in `AppStats.java` to the `*.workers.dev` address.

This copy is older; the live worker is in MedRAM-RAM/Aurel-Dashboard (`stats-worker`). The admin key is sent in a header (`curl -H "Authorization: Bearer $ADMIN_KEY" https://aurel-stats.medram.win/stats`), never in the address.

## Detailed statistics (4.72.0)
The app also sends brand, model code, marketing name, Android release and patch level, CPU cores, RAM, storage size and free space,
screen size, theme and the installed services. Models are shown by the name the phone is sold under: the app's own value
(`getprop`: `ro.product.marketname` and the other makers' keys, see `DeviceName.kt`), else the `device_names` table built from
Google's public device list, else the model code.
```
npx wrangler d1 execute jellyarr-stats --remote --file=migrate-4.72.sql     # once, on an older database
python3 seed-names.py names.sql && npx wrangler d1 execute jellyarr-stats --remote --file=names.sql
```
