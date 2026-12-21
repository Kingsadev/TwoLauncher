# TwoClient Paper backend

This Paper 1.21.11 plugin provides the first self-hosted TwoClient API: Mojang session verification, bearer-token refresh, saved skins/outfits/colors, public cosmetics/catalog assets, and the launcher version/art feeds.

## Build and install

Build with Java 21 and Maven:

```sh
mvn -B package
```

Copy `target/TwoClientBackend.jar` into the Paper server's `plugins` directory and restart it. The plugin API uses port `50073`; leave the Minecraft server on its configured game port.

The repository's `TwoClient Paper plugin` GitHub Actions workflow builds the jar and uploads it as the `twoclient-paper-plugin` workflow artifact. Locally built jars are written to `target/TwoClientBackend.jar`; the JAR is not committed to the repository.

The safe default binds only to `127.0.0.1` without TLS. For a public API, either configure a trusted HTTPS reverse proxy to this loopback listener or set `api.host` to the host's public interface, enable TLS, and put a PKCS#12 keystore at `plugins/TwoClientBackend/api.p12`. Set the keystore password in the environment variable named by `api.tls.password-env` (default `TWOCLIENT_API_KEYSTORE_PASSWORD`). Do not expose the API over plain HTTP: it carries bearer tokens.

Configure TwoLauncher under **Settings → APIs**:

- Set **Custom Social & Cosmetics API** to the public `https://` base URL.
- Set **Custom Content & Versions Host** to the same URL.
- Leave **Custom API Endpoint** unchanged unless you have a separate mod-loader manifest service.

The plugin's version metadata and art feeds start empty. Edit `plugins/TwoClientBackend/versions/metadata.json` and `arts.json`; restart the server after changing the cosmetics catalog. The catalog file contains `cosmetics` (player wardrobe groups), `store` (store rows), and `bundles` arrays. Cosmetic bundle ZIP files belong in `plugins/TwoClientBackend/assets/<asset-id>.zip`; the API serves them at `/asset/<asset-id>`. Use the shapes consumed by `twoclient_polyplus::api` in this repository. A store row should reference an `asset_id`; its corresponding wardrobe variant URL should be the full HTTPS `/asset/<asset-id>` URL.

## Current boundaries

This is an initial REST backend, not a complete replacement for Poly+. It advertises that WebSocket is unsupported, so the launcher leaves its social session disabled instead of reconnecting to a missing endpoint. It also does not implement checkout/payment routes or mod-loader manifest proxy routes. Vanilla game versions still come directly from Mojang. A Paper server plugin also cannot replace a client-side mod's nametag/tab renderer; no game-side renderer source is present in this repository, so this plugin alone will not change the badge on other servers or render cosmetics in-game.
