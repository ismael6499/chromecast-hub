#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const MODULES = ['app', 'tv-companion', 'wear'];

function parseStrings(filePath) {
  const xml = fs.readFileSync(filePath, 'utf8');
  const map = new Map();
  const duplicates = [];
  const regex = /<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g;
  let match;
  while ((match = regex.exec(xml)) !== null) {
    const key = match[1];
    const value = match[2].trim();
    if (map.has(key)) duplicates.push(key);
    map.set(key, value);
  }
  return { map, duplicates };
}

function extractPlaceholders(str) {
  return (str.match(/%\d+\$[sd]/g) || []).sort();
}

function auditModule(mod) {
  const enPath = path.join(ROOT, mod, 'src/main/res/values/strings.xml');
  const esPath = path.join(ROOT, mod, 'src/main/res/values-es/strings.xml');
  const layoutDir = path.join(ROOT, mod, 'src/main/res/layout');

  const en = parseStrings(enPath);
  const es = parseStrings(esPath);
  const errors = [];

  if (en.duplicates.length) errors.push(`[${mod}] Duplicate EN keys: ${en.duplicates.join(', ')}`);
  if (es.duplicates.length) errors.push(`[${mod}] Duplicate ES keys: ${es.duplicates.join(', ')}`);

  for (const [key, val] of en.map.entries()) {
    if (!es.map.has(key)) {
      errors.push(`[${mod}] Missing in values-es/strings.xml: ${key}`);
      continue;
    }
    const enPh = extractPlaceholders(val);
    const esPh = extractPlaceholders(es.map.get(key));
    if (JSON.stringify(enPh) !== JSON.stringify(esPh)) {
      errors.push(`[${mod}] Placeholder mismatch for "${key}": EN=${enPh.join(',')} vs ES=${esPh.join(',')}`);
    }
  }

  for (const key of es.map.keys()) {
    if (!en.map.has(key)) {
      errors.push(`[${mod}] Extra key in values-es/strings.xml: ${key}`);
    }
  }

  let layoutCount = 0;
  if (fs.existsSync(layoutDir)) {
    const layoutFiles = fs.readdirSync(layoutDir).filter(f => f.endsWith('.xml'));
    layoutCount = layoutFiles.length;
    const attrRegex = /android:(text|hint|contentDescription)="([^"]+)"/g;
    for (const file of layoutFiles) {
      const content = fs.readFileSync(path.join(layoutDir, file), 'utf8');
      let m;
      while ((m = attrRegex.exec(content)) !== null) {
        const attr = m[1];
        const val = m[2];
        if (!val.startsWith('@string/')) {
          errors.push(`[${mod}] Hardcoded android:${attr}="${val}" in ${file}`);
        } else {
          const refKey = val.slice('@string/'.length);
          if (!en.map.has(refKey)) {
            errors.push(`[${mod}] Missing "@string/${refKey}" referenced in ${file}`);
          }
        }
      }
    }
  }
  return { errors, keys: en.map.size, layouts: layoutCount };
}

function main() {
  const allErrors = [];
  let totalKeys = 0;
  let totalLayouts = 0;
  for (const mod of MODULES) {
    const res = auditModule(mod);
    allErrors.push(...res.errors);
    totalKeys += res.keys;
    totalLayouts += res.layouts;
  }

  if (allErrors.length > 0) {
    console.error('i18n audit FAILED:\n' + allErrors.map(e => ` - ${e}`).join('\n'));
    process.exit(1);
  }
  console.log(`i18n audit PASSED: ${totalKeys} EN/ES keys matched across ${totalLayouts} layouts in ${MODULES.join(', ')}.`);
}

main();
