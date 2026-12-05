import globals from 'globals';

// Reguli pentru greseli reale (identificatori nedefiniti, importuri si variabile nefolosite, cod
// inaccesibil), nu pentru stil. Frontendul nu are bundler, deci o eroare scapa altfel pana in browser.
const rules = {
  'no-undef': 'error',
  'no-unused-vars': ['error', { args: 'none', caughtErrors: 'none', ignoreRestSiblings: true }],
  'no-redeclare': 'error',
  'no-dupe-keys': 'error',
  'no-dupe-args': 'error',
  'no-dupe-else-if': 'error',
  'no-duplicate-case': 'error',
  'no-duplicate-imports': 'error',
  'no-const-assign': 'error',
  'no-import-assign': 'error',
  'no-self-assign': 'error',
  'no-self-compare': 'error',
  'no-unreachable': 'error',
  'no-unsafe-finally': 'error',
  'no-unsafe-negation': 'error',
  'no-unsafe-optional-chaining': 'error',
  'no-cond-assign': ['error', 'except-parens'],
  'no-constant-binary-expression': 'error',
  'no-loss-of-precision': 'error',
  'no-sparse-arrays': 'error',
  'no-template-curly-in-string': 'error',
  'use-isnan': 'error',
  'valid-typeof': 'error',
  eqeqeq: ['error', 'smart'],
};

export default [
  { ignores: ['target/**', 'node_modules/**', 'test-results/**', 'output/playwright/**'] },
  {
    files: ['frontend/js/**/*.js'],
    languageOptions: { ecmaVersion: 2024, sourceType: 'module', globals: globals.browser },
    rules,
  },
  {
    files: ['frontend/sw.js'],
    languageOptions: { ecmaVersion: 2024, sourceType: 'script', globals: globals.serviceworker },
    rules,
  },
  {
    // Testele de browser ruleaza in Node, dar trimit si functii executate in pagina.
    files: ['frontend/tests/**/*.mjs'],
    languageOptions: { ecmaVersion: 2024, sourceType: 'module', globals: { ...globals.node, ...globals.browser } },
    rules,
  },
  {
    files: ['frontend/scripts/**/*.mjs', 'scripts/**/*.mjs', 'eslint.config.mjs'],
    languageOptions: { ecmaVersion: 2024, sourceType: 'module', globals: globals.node },
    rules,
  },
  {
    // Verificarea publică rulează în Node și trimite funcții pentru execuție în pagină.
    files: ['frontend/scripts/public-check.mjs', 'frontend/scripts/rendered-page.mjs'],
    languageOptions: { globals: globals.browser },
  },
];
