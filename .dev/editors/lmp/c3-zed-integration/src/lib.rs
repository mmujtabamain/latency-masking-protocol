use zed_extension_api::{self as zed, lsp::CompletionKind, Result};

struct C3Extension;

const LANGUAGE_SERVER_SCRIPT: &str = r#"root=$1
shift
server="$root/common/c3/c3_ls"
compiler="$root/common/c3/c3c"
if [ -x "$compiler" ]; then
    set -- --compiler-path "$compiler" "$@"
fi
if [ -x "$server" ]; then
    exec "$server" --log-level=warn "$@"
fi
if command -v c3_ls >/dev/null 2>&1; then
    exec c3_ls --log-level=warn "$@"
fi
echo "c3_ls not found. Run ./setup.sh in $root." >&2
exit 127
"#;

impl zed::Extension for C3Extension {
    fn new() -> Self {
        Self
    }

    fn language_server_command(
        &mut self,
        _language_server_id: &zed::LanguageServerId,
        worktree: &zed::Worktree,
    ) -> Result<zed::Command> {
        Ok(zed::Command {
            command: "/bin/sh".to_string(),
            args: vec![
                "-c".to_string(),
                LANGUAGE_SERVER_SCRIPT.to_string(),
                "c3-lsp".to_string(),
                worktree.root_path(),
            ],
            env: Default::default(),
        })
    }

    fn label_for_completion(
        &self,
        _language_server_id: &zed::LanguageServerId,
        completion: zed::lsp::Completion,
    ) -> Option<zed::CodeLabel> {
        let precolon = "int x = s(a";
        let colon = ": ";
        let postcolon = " 5);\n";
        let colon_prelude = format!("{precolon}{colon}{postcolon}\n");

        let colon_span = zed::CodeLabelSpan::code_range({
            let start = precolon.len();
            start..start + colon.len()
        });

        let name = &completion.label;
        let detail = &completion.detail?;

        let (code, spans) = match completion.kind? {
            kind @ (CompletionKind::Variable
            | CompletionKind::Field
            | CompletionKind::Method
            | CompletionKind::Function) => {
                let mut ty_prelude = "def Mt = ";
                let ty = detail;
                let mut ty_post = ";\nint a = ";
                let mut call = "";

                if matches!(kind, CompletionKind::Function | CompletionKind::Method) {
                    call = "()";
                    if ty.starts_with("macro") {
                        ty_prelude = "";
                        ty_post = "{}\nint a = ";
                    }
                }

                let code = format!("{colon_prelude}{ty_prelude}{ty}{ty_post}{name}{call};");

                (
                    code,
                    vec![
                        zed::CodeLabelSpan::code_range({
                            let start =
                                colon_prelude.len() + ty_prelude.len() + ty.len() + ty_post.len();
                            start..start + name.len()
                        }),
                        colon_span,
                        zed::CodeLabelSpan::code_range({
                            let start = colon_prelude.len() + ty_prelude.len();
                            start..start + ty.len()
                        }),
                    ],
                )
            }

            _ => {
                let detail_prelude = "; ])>)";
                let name_prelude = "int a = ";
                let code = format!("{colon_prelude}{name_prelude}{name}{detail_prelude}{detail}");

                (
                    code,
                    vec![
                        zed::CodeLabelSpan::code_range({
                            let start = colon_prelude.len() + name_prelude.len();
                            start..start + name.len()
                        }),
                        colon_span,
                        zed::CodeLabelSpan::code_range({
                            let start = colon_prelude.len()
                                + name_prelude.len()
                                + name.len()
                                + detail_prelude.len();
                            start..start + detail.len()
                        }),
                    ],
                )
            }
        };

        Some(zed::CodeLabel {
            spans,
            filter_range: (0..name.len()).into(),
            code,
        })
    }
}

zed::register_extension!(C3Extension);
