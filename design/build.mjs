// Run node design/build.mjs after editing the standalone fragment.
import {readFileSync,writeFileSync} from 'node:fs'
const file=name=>new URL(name, import.meta.url)
const fragment=readFileSync(file('expenses.fragment.html'),'utf8')
writeFileSync(file('index.html'),`<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Tracker 0.15 · Interactive preview</title>
<style>body{margin:0;padding:16px 8px;background:radial-gradient(#d6d6de .8px,transparent 1px) 0 0/16px 16px,#f3f3f7}</style>
</head>
<body>
${fragment}
</body>
</html>
`)
