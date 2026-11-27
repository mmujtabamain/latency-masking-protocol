(func_definition
  body: (_) @function.inside) @function.around

(macro_declaration
  body: (_) @function.inside) @function.around

(struct_declaration
  body: (struct_body) @class.inside) @class.around

(bitstruct_declaration
  body: (bitstruct_body) @class.inside) @class.around

(enum_declaration
  body: (enum_body) @class.inside) @class.around

(interface_declaration
  body: (interface_body) @class.inside) @class.around

(line_comment)+ @comment.around
