# Private model API proxy

This Cloudflare Worker keeps the repository secrets `YUHHHH_HUGG` (Hugging Face) and `MOSSY_MODELS_API` (MossyModels) on the server. They must never be copied into Android resources, BuildConfig, Gradle properties, or APK assets.

## Required GitHub Actions secrets

- `YUHHHH_HUGG`
- `MOSSY_MODELS_API`
- `CLOUDFLARE_API_TOKEN` — Cloudflare API token with permission to manage/deploy Workers.
- `CLOUDFLARE_ACCOUNT_ID`

Run **Deploy private model API proxy** after adding all four. The workflow installs the two provider credentials as encrypted Worker secrets and deploys the proxy. It does not print secret values.

## Endpoints

- `GET /health` — provider configuration status (never returns secret values).
- `GET /hf/api/models?search=...` — authenticated Hugging Face model search.
- `GET /hf/api/models/{owner}/{repo}?blobs=true` — authenticated repository metadata.
- `GET /hf/{owner}/{repo}/resolve/{revision}/{file}` — authenticated file fetch/download.
- `GET /mossy/models` and `GET /mossy/models/search?... ` — MossyModels API proxy paths.

The Worker restricts proxy paths to the two named providers; it is not an open URL proxy. MossyModels download calls must include the real Turnstile response token in the header required by the provider. This proxy forwards Turnstile headers; it does not solve, skip, or forge the challenge.

## Important deployment note

The Android APK must be configured to call the deployed Worker URL before the live provider integration is usable from the phone. A GitHub Actions build cannot infer your Cloudflare `workers.dev` account subdomain. Do not embed provider API keys in the APK. The Worker deployment and APK build are separate workflows.
