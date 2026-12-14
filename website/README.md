# GhostMesh landing page

Use Node 24 and npm. Run `npm ci`, then `npm run dev`. Run `npm run build` to type-check and generate dist. Use `npm run preview` to inspect the production build.

## Release

- Add the signed Android release at `public/download/GhostMesh-v1.0.apk` before building. The APK is distributed separately. Serve the file as application/vnd.android.package-archive and exclude missing APKs from HTML fallback routing.
- Set VITE_SITE_URL to the public HTTPS origin at build time for absolute sharing and canonical URLs. Without it the preview image uses /social.png.
- Confirm pricing and the minimum supported Android version and update the FAQ in src/main.tsx.
- Publish dist at the site root. All fonts and artwork are local.
