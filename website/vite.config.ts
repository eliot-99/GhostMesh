import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

export default defineConfig(({ mode }) => {
  const origin = loadEnv(mode, ".").VITE_SITE_URL;
  return {
    plugins: [
      react(),
      tailwindcss(),
      {
        name: "social-urls",
        transformIndexHtml(html) {
          if (!origin) return html;
          const url = new URL("/", origin).href;
          return html
            .replace('content="/social.png"', 'content="' + url + 'social.png"')
            .replace(
              "</head>",
              '<link rel="canonical" href="' +
                url +
                '"><meta property="og:url" content="' +
                url +
                '"></head>',
            );
        },
      },
    ],
  };
});
