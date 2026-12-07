#!/usr/bin/env node
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const LAYOUT_DIR = path.join(ROOT, 'app/src/main/res/layout');

function parseXmlToJsonTree(xml) {
  const clean = xml.replace(/<\?xml[\s\S]*?\?>/g, '').replace(/<!--[\s\S]*?-->/g, '');
  const root = { tag: 'ROOT', attrs: {}, children: [] };
  const stack = [root];
  const tagRegex = /<\/?([A-Za-z0-9_.]+)([^>]*?)(\/?)>/g;
  let m;
  while ((m = tagRegex.exec(clean)) !== null) {
    const raw = m[0];
    const tag = m[1];
    const attrText = m[2];
    const selfClosing = m[3] === '/';
    const isClosing = raw.startsWith('</');

    if (isClosing) {
      if (stack.length > 1) stack.pop();
      continue;
    }

    const attrs = {};
    const attrRegex = /([A-Za-z0-9_:]+)="([^"]*)"/g;
    let a;
    while ((a = attrRegex.exec(attrText)) !== null) {
      attrs[a[1]] = a[2];
    }
    const node = { tag, attrs, children: [] };
    stack[stack.length - 1].children.push(node);
    if (!selfClosing) {
      stack.push(node);
    }
  }
  return root.children[0];
}

function collectNodes(node, out = []) {
  if (!node) return out;
  out.push(node);
  for (const child of node.children) {
    collectNodes(child, out);
  }
  return out;
}

function main() {
  const layouts = {};
  for (const file of fs.readdirSync(LAYOUT_DIR).filter(f => f.endsWith('.xml'))) {
    const xml = fs.readFileSync(path.join(LAYOUT_DIR, file), 'utf8');
    layouts[file] = parseXmlToJsonTree(xml);
  }

  const mainNodes = collectNodes(layouts['activity_main.xml']);
  const mainIds = new Set(
    mainNodes
      .map(n => n.attrs['android:id'])
      .filter(Boolean)
      .map(id => id.replace('@+id/', '').replace('@id/', ''))
  );

  const requiredIds = [
    'btnBatchActions',
    'btnManageTvs',
    'chipGroupTvs',
    'cardStatus',
    'viewStatusDot',
    'tvActiveName',
    'tvActiveSubtitle',
    'btnStatusAction',
    'layoutTelemetryRow',
    'togglePadMode',
    'btnModeDpad',
    'btnModeTouchpad',
    'btnKeyboard',
    'containerDpad',
    'btnDpadUp',
    'btnDpadDown',
    'btnDpadLeft',
    'btnDpadRight',
    'btnDpadCenter',
    'containerTouchpad',
    'touchpadView',
    'btnBack',
    'btnHome',
    'btnSearch',
    'btnPower',
    'btnRewind',
    'btnPlayPause',
    'btnFastForward',
    'btnVolDown',
    'btnMute',
    'btnVolUp',
    'btnAddShortcut',
    'rvAppShortcuts',
  ];

  const missing = requiredIds.filter(id => !mainIds.has(id));
  const errors = [];
  if (missing.length) {
    errors.push(`Missing required UI IDs in activity_main.xml: ${missing.join(', ')}`);
  }

  // Verify ImageButtons have contentDescription
  for (const [file, tree] of Object.entries(layouts)) {
    for (const node of collectNodes(tree)) {
      if (node.tag === 'ImageButton' && !node.attrs['android:contentDescription']) {
        errors.push(`ImageButton missing contentDescription in ${file}: ${node.attrs['android:id']}`);
      }
    }
  }

  if (errors.length) {
    console.error('Virtual DOM UI audit FAILED:\n' + errors.map(e => ` - ${e}`).join('\n'));
    process.exit(1);
  }
  console.log(`Virtual DOM UI audit PASSED: ${Object.keys(layouts).length} layouts, ${mainIds.size} main IDs verified.`);
}

main();
