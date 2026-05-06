#!/usr/bin/env node
// Usage: node launcher.js <open|launch> <name>

const fs = require('fs');
const path = require('path');
const os = require('os');
const childProcess = require('child_process');
const readline = require('readline');

const WORKSPACE_ROOT = process.cwd();
const SCRIPT_ROOT = __dirname;
const MAX_SEARCH_RESULTS = 10;
const QUICK_SEARCH_DEPTH = 4;
const DEEP_SEARCH_DEPTH = 7;
const MAX_VISITED_PATHS = 25000;
const SKIP_DIRS = new Set([
    '.git',
    'node_modules',
    'target',
    '$Recycle.Bin',
    'System Volume Information'
]);

function normalize(name) {
    return String(name || '')
        .toLowerCase()
        .replace(/[_-]+/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
}

function loadAliases() {
    const candidates = [
        path.join(SCRIPT_ROOT, 'aliases.json'),
        path.join(WORKSPACE_ROOT, 'aliases.json')
    ];

    for (const file of candidates) {
        if (!fs.existsSync(file)) {
            continue;
        }
        try {
            return JSON.parse(fs.readFileSync(file, 'utf8'));
        } catch (_error) {
            console.warn(`Failed to parse ${file}, trying next source...`);
        }
    }

    return {
        chrome: {
            win: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
            mac: 'open -a "Google Chrome"',
            linux: 'google-chrome'
        },
        vscode: {
            win: 'code',
            mac: 'code',
            linux: 'code'
        },
        'os index': {
            win: 'explorer.exe',
            mac: 'open /',
            linux: 'xdg-open /'
        }
    };
}

function findAlias(aliasMap, query) {
    const nq = normalize(query);

    for (const key of Object.keys(aliasMap)) {
        if (normalize(key) === nq) {
            return aliasMap[key];
        }
    }

    for (const key of Object.keys(aliasMap)) {
        if (normalize(key).includes(nq) || nq.includes(normalize(key))) {
            return aliasMap[key];
        }
    }

    return null;
}

function commandForPlatform(entry) {
    if (!entry) {
        return null;
    }

    if (typeof entry === 'string') {
        return entry;
    }

    if (process.platform === 'win32') {
        return entry.win || entry.command || null;
    }

    if (process.platform === 'darwin') {
        return entry.mac || entry.command || null;
    }

    return entry.linux || entry.command || null;
}

function formatLaunchCommand(cmd) {
    if (!cmd) {
        return null;
    }

    if (process.platform !== 'win32') {
        return cmd;
    }

    if (/^([a-z]:\\|\\\\)/i.test(cmd) || cmd.toLowerCase().endsWith('.exe')) {
        const quoted = cmd.startsWith('"') ? cmd : `"${cmd}"`;
        return `start "" ${quoted}`;
    }

    return cmd;
}

function splitTokens(normalizedQuery) {
    return normalizedQuery.split(' ').filter(Boolean);
}

function computeMatchScore(normalizedName, normalizedQuery, tokens) {
    let score = 0;
    if (normalizedName === normalizedQuery) {
        score += 120;
    }
    if (normalizedName.includes(normalizedQuery)) {
        score += 70;
    }

    let matchedTokens = 0;
    for (const token of tokens) {
        if (normalizedName.includes(token)) {
            matchedTokens += 1;
            score += 15;
        }
    }

    if (tokens.length > 0 && matchedTokens === tokens.length) {
        score += 35;
    }

    // Slightly favor shorter names when scores are close.
    score -= Math.min(normalizedName.length, 80) * 0.1;
    return score;
}

function isLikelyMatch(normalizedName, normalizedQuery, tokens) {
    if (!normalizedName) {
        return false;
    }
    if (normalizedName.includes(normalizedQuery)) {
        return true;
    }
    if (tokens.length === 0) {
        return false;
    }

    let matched = 0;
    for (const token of tokens) {
        if (normalizedName.includes(token)) {
            matched += 1;
        }
    }

    if (tokens.length === 1) {
        return matched === 1;
    }

    return matched >= Math.ceil(tokens.length * 0.7);
}

function addCandidate(resultsByPath, fullPath, entryName, isDir, normalizedQuery, tokens) {
    const normalizedName = normalize(entryName);
    if (!isLikelyMatch(normalizedName, normalizedQuery, tokens)) {
        return;
    }

    const score = computeMatchScore(normalizedName, normalizedQuery, tokens);
    const existing = resultsByPath.get(fullPath);
    if (!existing || score > existing.score) {
        resultsByPath.set(fullPath, {
            path: fullPath,
            name: entryName,
            isDir,
            score
        });
    }
}

function walk(dir, depth, normalizedQuery, tokens, resultsByPath, seen, counters) {
    if (!fs.existsSync(dir) || depth < 0 || seen.size >= MAX_VISITED_PATHS) {
        return;
    }

    counters.visited += 1;
    if (counters.visited > MAX_VISITED_PATHS) {
        return;
    }

    let entries = [];
    try {
        entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch (_error) {
        return;
    }

    for (const entry of entries) {
        const full = path.join(dir, entry.name);

        if (seen.has(full)) {
            continue;
        }
        seen.add(full);

        addCandidate(resultsByPath, full, entry.name, entry.isDirectory(), normalizedQuery, tokens);

        if (entry.isDirectory()) {
            if (SKIP_DIRS.has(entry.name) || entry.isSymbolicLink()) {
                continue;
            }
            walk(full, depth - 1, normalizedQuery, tokens, resultsByPath, seen, counters);
        }
    }
}

function getWindowsDriveRoots() {
    if (process.platform !== 'win32') {
        return [];
    }

    try {
        const command = 'powershell -NoProfile -Command "Get-PSDrive -PSProvider FileSystem | Select-Object -ExpandProperty Root"';
        const output = childProcess.execSync(command, { stdio: ['ignore', 'pipe', 'ignore'] }).toString('utf8');
        return output
            .split(/\r?\n/)
            .map((line) => line.trim())
            .filter(Boolean)
            .filter((root) => /^[A-Za-z]:\\$/.test(root));
    } catch (_error) {
        return [];
    }
}

function uniqueExistingPaths(paths) {
    const seen = new Set();
    const result = [];
    for (const p of paths) {
        if (!p || seen.has(p)) {
            continue;
        }
        seen.add(p);
        if (fs.existsSync(p)) {
            result.push(p);
        }
    }
    return result;
}

function buildSearchLocations() {
    const home = os.homedir();
    const priority = [
        path.join(home, 'Desktop'),
        path.join(home, 'Documents'),
        path.join(home, 'Downloads'),
        WORKSPACE_ROOT
    ];

    // Add common project folders plus Windows Recent for better discoverability.
    const projectHints = [
        path.join(home, 'Projects'),
        path.join(home, 'Code'),
        path.join(home, 'source', 'repos')
    ];

    if (process.platform === 'win32') {
        projectHints.push(path.join(process.env.APPDATA || '', 'Microsoft', 'Windows', 'Recent'));
    }

    const broad = [
        ...priority,
        ...projectHints,
        ...getWindowsDriveRoots()
    ];

    return {
        priority: uniqueExistingPaths(priority),
        broad: uniqueExistingPaths(broad)
    };
}

function searchFiles(query) {
    const normalizedQuery = normalize(query);
    const tokens = splitTokens(normalizedQuery);
    const resultsByPath = new Map();
    const seen = new Set();
    const counters = { visited: 0 };
    const plan = buildSearchLocations();

    // Pass 1: quick common locations.
    for (const location of plan.priority) {
        walk(location, QUICK_SEARCH_DEPTH, normalizedQuery, tokens, resultsByPath, seen, counters);
        if (resultsByPath.size >= MAX_SEARCH_RESULTS) {
            break;
        }
    }

    // Pass 2: broader all-assets search if quick pass is insufficient.
    if (resultsByPath.size < 3) {
        for (const location of plan.broad) {
            walk(location, DEEP_SEARCH_DEPTH, normalizedQuery, tokens, resultsByPath, seen, counters);
            if (resultsByPath.size >= MAX_SEARCH_RESULTS || counters.visited >= MAX_VISITED_PATHS) {
                break;
            }
        }
    }

    return Array.from(resultsByPath.values())
        .sort((a, b) => b.score - a.score)
        .slice(0, MAX_SEARCH_RESULTS);
}

function openCommandForPath(targetPath) {
    if (process.platform === 'win32') {
        return `start "" "${targetPath}"`;
    }
    if (process.platform === 'darwin') {
        return `open "${targetPath}"`;
    }
    return `xdg-open "${targetPath}"`;
}

function promptChoice(candidates) {
    return new Promise((resolve) => {
        const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
        rl.question('Choose a number (or 0 to cancel): ', (answer) => {
            rl.close();
            const n = Number(answer || 0);
            if (!Number.isInteger(n) || n < 1 || n > candidates.length) {
                resolve(null);
                return;
            }
            resolve(candidates[n - 1]);
        });
    });
}

async function main() {
    const args = process.argv.slice(2);
    if (args.length < 2) {
        console.log('Usage: node launcher.js <open|launch> <name>');
        process.exit(1);
    }

    const action = normalize(args[0]);
    if (action !== 'open' && action !== 'launch') {
        console.log('Only "open" and "launch" are supported.');
        process.exit(1);
    }

    const name = args.slice(1).join(' ');
    const aliasMap = loadAliases();
    const alias = findAlias(aliasMap, name);

    if (alias) {
        const cmd = formatLaunchCommand(commandForPlatform(alias));
        if (!cmd) {
            console.log('Alias matched, but no command is available for this OS.');
            process.exit(1);
        }
        console.log('Alias found. Exact launch command:');
        console.log(cmd);
        return;
    }

    console.log('No app alias found. Searching likely file locations...');
    const matches = searchFiles(name);

    if (matches.length === 0) {
        console.log('No plausible file or folder found.');
        console.log('Tip: add an app alias in aliases.json, or store files in Desktop/Documents/Downloads/project folders for easier matching.');
        return;
    }

    if (matches.length === 1) {
        console.log('One candidate found:');
        console.log(`1) ${matches[0].path}`);
        console.log('Exact open command:');
        console.log(openCommandForPath(matches[0].path));
        return;
    }

    console.log('Multiple candidates found:');
    matches.forEach((m, i) => {
        console.log(`${i + 1}) ${m.path}`);
    });

    const selected = await promptChoice(matches);
    if (!selected) {
        console.log('No selection made.');
        return;
    }

    console.log('Selected candidate open command:');
    console.log(openCommandForPath(selected.path));
}

main();
