import assert from "node:assert/strict";
import path from "node:path";
import test from "node:test";
import { findRepoLocalBinary, resolveWorkspacePath } from "../path-utils.mjs";

const folder = path.resolve("/work/latency-masking-protocol");
const home = path.resolve("/home/developer");

test("leaves absolute paths alone", () => {
	assert.equal(
		resolveWorkspacePath("/opt/c3/bin/c3c", { folder, home }),
		path.normalize("/opt/c3/bin/c3c"),
	);
});

test("expands workspaceFolder", () => {
	assert.equal(
		resolveWorkspacePath("${workspaceFolder}/common/c3/c3_ls", { folder, home }),
		path.join(folder, "common/c3/c3_ls"),
	);
});

test("expands workspaceRoot", () => {
	assert.equal(
		resolveWorkspacePath("${workspaceRoot}/common/c3/c3c", { folder, home }),
		path.join(folder, "common/c3/c3c"),
	);
});

test("expands a leading tilde", () => {
	assert.equal(resolveWorkspacePath("~", { folder, home }), home);
	assert.equal(
		resolveWorkspacePath("~/bin/c3fmt", { folder, home }),
		path.join(home, "bin/c3fmt"),
	);
});

test("resolves relative paths against the first workspace folder", () => {
	assert.equal(
		resolveWorkspacePath("common/c3/c3_ls", { folder, home }),
		path.join(folder, "common/c3/c3_ls"),
	);
});

test("returns null when a workspace-relative path has no workspace", () => {
	assert.equal(resolveWorkspacePath("${workspaceFolder}/common/c3/c3_ls", { folder: null, home }), null);
	assert.equal(resolveWorkspacePath("common/c3/c3_ls", { folder: null, home }), null);
});

test("keeps absolute paths without a workspace", () => {
	assert.equal(
		resolveWorkspacePath("/opt/c3/bin/c3c", { folder: null, home }),
		path.normalize("/opt/c3/bin/c3c"),
	);
});

test("finds repository-local binaries only when they exist", () => {
	const expected = path.join(folder, "common", "c3", "c3_ls");

	assert.equal(
		findRepoLocalBinary("c3_ls", { folder, exists: (candidate) => candidate === expected }),
		expected,
	);
	assert.equal(
		findRepoLocalBinary("c3_ls", { folder, exists: () => false }),
		null,
	);
	assert.equal(findRepoLocalBinary("c3_ls", { folder: null, exists: () => true }), null);
});
