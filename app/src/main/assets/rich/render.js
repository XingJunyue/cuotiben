// 错题本：Markdown + LaTeX 渲染（本地 KaTeX + marked，无网络）。
// 先把公式抠出来换成占位符，Markdown 解析完再把 KaTeX 结果放回去，避免下划线/反斜杠被 Markdown 吃掉。
(function (root) {
  var MATH = /\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\\]|\\\(([\s\S]+?)\\\)|\$([^\$\n]+?)\$/g;
  function toHtml(src, katex, marked) {
    var math = [];
    var s = String(src || '').replace(MATH, function (m, a, b, c, d) {
      var disp = a !== undefined || b !== undefined;
      math.push([a || b || c || d, disp]);
      return '\u0000M' + (math.length - 1) + '\u0000';
    });
    s = s.replace(/&/g, '&amp;').replace(/</g, '&lt;');
    var html = marked.parse(s, { breaks: true, gfm: true });
    return html.replace(/\u0000M(\d+)\u0000/g, function (m, i) {
      var t = math[+i];
      try { return katex.renderToString(t[0], { displayMode: t[1], throwOnError: false, output: 'html' }); }
      catch (e) { return t[0]; }
    });
  }
  root.cuotiRich = { toHtml: toHtml };
})(typeof window !== 'undefined' ? window : globalThis);
