import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const PLACEHOLDER = /\$\{(?:workspaceFolder|workspaceRoot)\}/;
const PLACEHOLDER_ALL = /\$\{(?:workspaceFolder|workspaceRoot)\}/g;

// Expands the path forms a workspace setting can reasonably contain. A setting that
// names the workspace cannot be resolved without one, so it resolves to null rather
// than to a path under the filesystem root.
export function resolveWorkspacePath(value, options = {}) {
	if (!value) return null;

	const folder = options.folder ?? null;
	const home = options.home ?? os.homedir();

	let expanded = value;
	if (PLACEHOLDER.test(expanded)) {
		if (!folder) return null;
		expanded = expanded.replace(PLACEHOLDER_ALL, folder);
	}

	if (expanded === "~") {
		expanded = home;
	} else if (expanded.startsWith("~/")) {
		expanded = path.join(home, expanded.slice(2));
	}

	if (path.isAbsolute(expanded)) return path.normalize(expanded);
	if (!folder) return null;

	return path.resolve(folder, expanded);
}

export function findRepoLocalBinary(name, options = {}) {
	const folder = options.folder ?? null;
	const exists = options.exists ?? fs.existsSync;

	if (!folder) return null;

	const candidate = path.join(folder, "common", "c3", name);
	return exists(candidate) ? candidate : null;
}
