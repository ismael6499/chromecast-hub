#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const EN_PATH = path.join(ROOT, 'app/src/main/res/values/strings.xml');
const ES_PATH = path.join(ROOT, 'app/src/main/res/values-es/strings.xml');
const LAYOUT_DIR = path.join(ROOT, 'app/src/main/res/layout');

function parseStrings(filePath) {
  const xml = fs.readFileSync(filePath, 'utf8');
  const map = new Map();
  const duplicates = [];
  const regex = /<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g;
  let match;
  while ((match = regex.exec(xml)) !== null) {
    const key = match[1];
    const value = match[2].trim();
    if (map.has(key)) {
      duplicates.push(key);
    }
    map.set(key, value);
  }
  return { map, duplicates };
}

function extractPlaceholders(str) {
  return (str.match(/%\d+\$[sd]/g) || []).sort();
}

function main() {
  const en = parseStrings(EN_PATH);
  const es = parseStrings(ES_PATH);

  const errors = [];
  if (en.duplicates.length) errors.push(`Duplicate EN keys: ${en.duplicates.join(', ')}`);
  if (es.duplicates.length) errors.push(`Duplicate ES keys: ${es.duplicates.join(', ')}`);

  for (const [key, val] of en.map.entries()) {
    if (!es.map.has(key)) {
      errors.push(`Missing in values-es/strings.xml: ${key}`);
      continue;
    }
    const enPh = extractPlaceholders(val);
    const esPh = extractPlaceholders(es.map.get(key));
    if (JSON.stringify(enPh) !== JSON.stringify(esPh)) {
      errors.push(`Placeholder mismatch for "${key}": EN=${enPh.join(',')} vs ES=${esPh.join(',')}`);
    }
  }

  for (const key of es.map.keys()) {
    if (!en.map.has(key)) {
      errors.push(`Extra key in values-es/strings.xml not in default: ${key}`);
    }
  }

  // Scan XML layouts for hardcoded UI attributes
  const layoutFiles = fs.readdirSync(LAYOUT_DIR).filter(f => f.endsWith('.xml'));
  const attrRegex = /android:(text|hint|contentDescription)="([^"]+)"/g;
  for (const file of layoutFiles) {
    const content = fs.readFileSync(path.join(LAYOUT_DIR, file), 'utf8');
    let m;
    while ((m = attrRegex.exec(content)) !== null) {
      const attr = m[1];
      const val = m[2];
      if (!val.startsWith('@string/')) {
        errors.push(`Hardcoded android:${attr}="${val}" in ${file}`);
      } else {
        const refKey = val.slice('@string/'.length);
        if (!en.map.has(refKey)) {
          errors.push(`Missing string resource "@string/${refKey}" referenced in ${file}`);
        }
      }
    }
  }

  if (errors.length > 0) {
    console.error('i18n audit FAILED:\n' + errors.map(e => ` - ${e}`).join('\n'));
    process.exit(1);
  }
  console.log(`i18n audit PASSED: ${en.map.size} EN/ES keys matched across ${layoutFiles.length} layouts.`);
}

main();
