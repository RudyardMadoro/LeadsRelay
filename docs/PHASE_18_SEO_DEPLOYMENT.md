# Phase 18 · SEO and hosting

## Build contract

Run `npm run build` in frontend with Node 22.12 or 24. Export `PUBLIC_WEBSITE_URL` into that build process. The default is http://localhost:4200 for development. Set the approved bare HTTPS origin for each nonlocal release. Exclude paths, fragments, credentials and query strings. Changing only the running backend environment cannot change generated files.

[marketing.mjs](../frontend/scripts/marketing.mjs) runs after Angular builds. Publish the full `frontend/dist/leadsrelay-frontend/browser` directory together. It contains the shared assets, root index.html, one index.html for each additional marketing path, app.html, sitemap.xml and robots.txt. Check the origin in the output before promotion. A direct `ng build` or `ng serve` bypasses generation.

Each public shell carries a unique title and description, canonical, Open Graph, Twitter summary and SoftwareApplication JSON-LD. The public layout updates these on client navigation and removes its tags on exit. The sitemap contains 27 canonical public locations. Policy drafts are noindex. Aliases, account flows, verification links, private destinations and payment callbacks do not belong in the sitemap. The shared mark is SVG. Verify external preview support before launch and use a reviewed raster card if required by a target service.

## Rendering choice

The current router restores a browser session before deciding whether the root and three integration routes are public. The authenticated application also relies on browser-only storage and window APIs. The generated heads let metadata readers inspect stable information without making API calls at build time. Page content renders in Angular, including current prices. Full Angular SSR and prerendered body content are deferred. A crawler without JavaScript gets the metadata shell. Review body indexing in search tools on the target host. Never prerender with a signed-in session.

## Hosting rules

1. Serve over HTTPS on the same origin used by the public build and the existing `ALLOWED_ORIGIN`. Configure trusted proxy address handling for rate limits. Strip spoofed forwarding headers at the edge. Preserve request methods, cookies, query strings and redirect paths for callbacks. Keep Spring management endpoints off the public site.
2. Proxy `/api/` directly to Spring. Preserve errors and existing browser-origin checks. Disable shared caching of API responses, especially authentication, billing and private JSON. Keep bodies and sensitive query parameters out of logs.
3. Resolve `/` to `/index.html` and public routes such as `/solutions/real-estate` to `/solutions/real-estate/index.html` before generic SPA rewrites. Prefer extensionless canonical URLs without a trailing slash. Resolve static assets, robots.txt and sitemap.xml as files. Missing assets should return HTTP 404. Serve hashed assets with long immutable caching and revalidate HTML, sitemap and robots on release.
4. Rewrite remaining application routes, including direct login, onboarding, invitation, integration settings, verification and billing return URLs, to `/app.html` internally. The fallback is noindex and contains no user data. Avoid redirects that lose tokens or references. Where the edge knows the application route list, serve the same fallback with HTTP 404 for unknown paths. A generic SPA fallback can return HTTP 200 even though Angular shows a missing-page view.
5. Validate any content security policy against Angular, local fonts and the JSON-LD. Preserve the Phase 17 gateway configuration and provider return policy. Never embed credentials or workspace IDs in public HTML.

## Smoke check after publishing a test build

- Inspect response source before JavaScript on the homepage, a nested solution, an integration and pricing. Confirm canonical, title, description, mark URL and structured data. Check no development origins or static prices are present.
- Fetch every sitemap entry. Confirm the crawler policy is served as text and sitemap as XML. Confirm policy drafts and app.html remain noindex and absent from the sitemap.
- Check signed-out and signed-in root and integration navigation, private deep links, missing pages and a synthetic verification link. Confirm no response crosses sessions through a CDN.
- Verify performance, accessibility, indexing and social previews on the actual host. No production scores or crawler acceptance are implied by a successful build.
