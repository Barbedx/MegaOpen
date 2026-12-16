import { defineConfig } from 'vite';

export default defineConfig({
  base: './',
  build: { target: 'es2022' },
  define: {
    // CI passes the run number; local builds are "dev".
    __APP_VERSION__: JSON.stringify(process.env.APP_BUILD ? `b${process.env.APP_BUILD}` : 'dev'),
  },
});
