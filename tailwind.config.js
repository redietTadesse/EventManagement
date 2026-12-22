/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{js,jsx,ts,tsx}'],
  theme: {
    extend: {
      colors: {
        navy: '#25192f',
        ice:  '#f0e7f8',
        green: { DEFAULT: '#754c90' },
        amber: { DEFAULT: '#b45309' },
        rose:  { DEFAULT: '#be123c' },
      },
    },
  },
  plugins: [],
};

