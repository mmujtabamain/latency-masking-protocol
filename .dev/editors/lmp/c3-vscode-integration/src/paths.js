import fs from "node:fs";
import vscode from "vscode";
import { findRepoLocalBinary, resolveWorkspacePath } from "./path-utils.mjs";

export function workspaceFolder() {
	return vscode.workspace.workspaceFolders?.[0]?.uri.fsPath ?? null;
}

export function resolveConfiguredPath(section, key) {
	const value = vscode.workspace.getConfiguration(section).get(key);
	return resolveWorkspacePath(value, { folder: workspaceFolder() });
}

export function repoLocalBinary(name) {
	return findRepoLocalBinary(name, {
		folder: workspaceFolder(),
		exists: fs.existsSync,
	});
}

// The scope a path setting actually comes from, so clearing it removes the value
// that is shadowing the managed install instead of writing to an unrelated scope.
export function pathSettingTarget(section, key) {
	const inspected = vscode.workspace.getConfiguration(section).inspect(key);

	if (inspected?.workspaceFolderValue !== undefined) {
		return vscode.ConfigurationTarget.WorkspaceFolder;
	}
	if (inspected?.workspaceValue !== undefined) {
		return vscode.ConfigurationTarget.Workspace;
	}
	return vscode.ConfigurationTarget.Global;
}
