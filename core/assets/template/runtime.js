/*
 * Parink 模板运行时：在独立 JS 隔离环境里执行 EJS 模板、变量、世界书查询与注入。
 * 一次调用就是一个自包含的任务，输入 JSON 进，输出 JSON 出，不回调宿主。
 *
 * 依赖：先加载 lodash（全局 _）和 ejs（全局 ejs）。
 * 入口：GoRPTemplate.run(inputJson) -> Promise<outputJson>
 */
(function (root) {
    'use strict';
    var _ = root._;
    var ejs = root.ejs;

    var DEFAULT_CHAR_DEFINE = '<% if (name) { %><<%- name %>>\n<% if (system_prompt) { %>System: <%- system_prompt %>\n<% } %>' +
        'name: <%- name %>\n<% if (personality) { %>personality: <%- personality %>\n<% } %>' +
        '<% if (description) { %>description: <%- description %>\n<% } %>' +
        '<% if (message_example) { %>example:\n<%- message_example %>\n<% } %>' +
        '<% if (depth_prompt) { %>System: <%- depth_prompt %>\n<% } %></<%- name %>><% } %>';

    // ---------- 装饰器 ----------

    function parseDecorators(content) {
        content = content || '';
        if (!content.startsWith('@@')) return [[], content];
        var decorators = [];
        var start = 0;
        while (start < content.length && content.startsWith('@@', start) && !content.startsWith('@@@', start)) {
            var end = content.indexOf('\n', start);
            if (end === -1) end = content.length;
            decorators.push(content.substring(start, end).replace(/\r$/, '').trim());
            start = end + 1;
        }
        return [decorators, content.substring(Math.min(start, content.length))];
    }

    function decoratorNames(entry) {
        return parseDecorators(entry.content)[0].map(function (d) { return d.split(/\s+/)[0]; });
    }

    function isSpecialEntry(entry) {
        var names = decoratorNames(entry);
        var comment = entry.comment || '';
        var has = function (n) { return names.indexOf(n) !== -1; };
        return has('@@initial_variables') || comment.includes('[InitialVariables]') || comment.includes('@INJECT') ||
            has('@@only_preload') || comment.includes('[GENERATE:') || comment.includes('[RENDER:') ||
            has('@@generate_before') || has('@@generate_after') || has('@@render_before') || has('@@render_after');
    }

    // 兼容旧设定模式：特殊条目在“禁用”标记时才算启用。
    function isEnabled(entry) {
        if (decoratorNames(entry).indexOf('@@always_enabled') !== -1) return true;
        return isSpecialEntry(entry) ? !!entry.disable : !entry.disable;
    }

    // ---------- YAML（够用的子集：映射、列表、标量、行内 [] {}、| > 块） ----------

    function parseScalar(s) {
        s = s.trim();
        if (s === '' || s === '~' || /^null$/i.test(s)) return null;
        if (s[0] === '"') return JSON.parse(s);
        if (s[0] === "'") return s.slice(1, -1).replace(/''/g, "'");
        if (s[0] === '[' || s[0] === '{') return parseFlow(s);
        if (/^(true|false)$/i.test(s)) return s.toLowerCase() === 'true';
        if (/^[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?$/.test(s)) return Number(s);
        return s;
    }

    function parseFlow(s) {
        var i = 0;
        function ws() { while (i < s.length && /\s/.test(s[i])) i++; }
        function value() {
            ws();
            if (s[i] === '[') {
                i++; var arr = [];
                for (ws(); s[i] !== ']'; ws()) {
                    if (i >= s.length) throw new Error('YAML: 缺少 ]');
                    arr.push(value()); ws();
                    if (s[i] === ',') i++;
                }
                i++; return arr;
            }
            if (s[i] === '{') {
                i++; var obj = {};
                for (ws(); s[i] !== '}'; ws()) {
                    if (i >= s.length) throw new Error('YAML: 缺少 }');
                    var key = String(value()); ws();
                    if (s[i] !== ':') throw new Error('YAML: 缺少 :');
                    i++; obj[key] = value(); ws();
                    if (s[i] === ',') i++;
                }
                i++; return obj;
            }
            if (s[i] === '"' || s[i] === "'") {
                var q = s[i], j = i + 1;
                while (j < s.length && !(s[j] === q && s[j - 1] !== '\\')) j++;
                var raw = s.substring(i, j + 1);
                i = j + 1;
                return parseScalar(raw);
            }
            var k = i;
            while (i < s.length && ',]}:'.indexOf(s[i]) === -1) i++;
            return parseScalar(s.substring(k, i));
        }
        var result = value();
        return result;
    }

    function stripComment(s) {
        if (s[0] === '"' || s[0] === "'") return s;
        return s.replace(/\s+#.*$/, '');
    }

    function splitKey(t) {
        if (t[0] === '[' || t[0] === '{' || t === '-' || t.startsWith('- ')) return null;
        if (t[0] === '"' || t[0] === "'") {
            var close = t.indexOf(t[0], 1);
            while (close !== -1 && t[0] === '"' && t[close - 1] === '\\') close = t.indexOf('"', close + 1);
            if (close === -1 || t[close + 1] !== ':' || (t[close + 2] !== undefined && t[close + 2] !== ' ')) return null;
            return [parseScalar(t.substring(0, close + 1)), t.substring(close + 2).trim()];
        }
        var m = /^([^#]*?)\s*:(?:\s+(.*))?$/.exec(t);
        if (!m || m[1] === '') return null;
        return [m[1], (m[2] || '').trim()];
    }

    function parseYaml(src) {
        var lines = src.replace(/\t/g, '  ').split(/\r?\n/);
        var i = 0;
        function indentOf(l) { return l.match(/^ */)[0].length; }
        function skip() { while (i < lines.length && /^\s*(#.*)?$/.test(lines[i])) i++; }
        function isItem(t) { return t === '-' || t.startsWith('- '); }

        function node(minIndent) {
            skip();
            if (i >= lines.length) return null;
            var ind = indentOf(lines[i]);
            if (ind < minIndent) return null;
            var t = lines[i].trim();
            if (isItem(t)) return seq(ind);
            if (splitKey(t)) return map(ind);
            i++;
            return parseScalar(stripComment(t));
        }

        function inline(rest, ind) {
            rest = stripComment(rest);
            var block = /^([|>])[-+]?$/.exec(rest);
            if (!block) return parseScalar(rest);
            var body = [];
            var bodyIndent = -1;
            while (i < lines.length) {
                var l = lines[i];
                if (l.trim() === '') { body.push(''); i++; continue; }
                var li = indentOf(l);
                if (li <= ind) break;
                if (bodyIndent < 0) bodyIndent = li;
                body.push(l.substring(Math.min(li, bodyIndent)));
                i++;
            }
            while (body.length && body[body.length - 1] === '') body.pop();
            return block[1] === '|' ? body.join('\n') : body.join(' ').replace(/ ?\n ?/g, '\n');
        }

        function seq(ind) {
            var arr = [];
            for (;;) {
                skip();
                if (i >= lines.length || indentOf(lines[i]) !== ind) break;
                var t = lines[i].trim();
                if (!isItem(t)) break;
                var rest = t.substring(1).trim();
                if (!rest) { i++; arr.push(node(ind + 1)); continue; }
                if (splitKey(rest)) { lines[i] = ' '.repeat(ind + 2) + rest; arr.push(map(ind + 2)); continue; }
                i++;
                arr.push(inline(rest, ind));
            }
            return arr;
        }

        function map(ind) {
            var obj = {};
            for (;;) {
                skip();
                if (i >= lines.length || indentOf(lines[i]) !== ind) break;
                var kv = splitKey(lines[i].trim());
                if (!kv) break;
                i++;
                if (kv[1] !== '') { obj[kv[0]] = inline(kv[1], ind); continue; }
                skip();
                if (i < lines.length && indentOf(lines[i]) === ind && isItem(lines[i].trim())) obj[kv[0]] = seq(ind);
                else obj[kv[0]] = node(ind + 1);
            }
            return obj;
        }

        var result = node(0);
        skip();
        if (i < lines.length) throw new Error('YAML: 无法解析第 ' + (i + 1) + ' 行');
        return result;
    }

    function parseJSON(text) {
        try {
            return JSON.parse(text);
        } catch (e) {
            var fixed = String(text).replace(/^\s*```\w*\s*|\s*```\s*$/g, '').replace(/,(\s*[}\]])/g, '$1');
            try {
                return JSON.parse(fixed);
            } catch (e2) {
                return parseYaml(fixed);
            }
        }
    }

    // ---------- JSON Patch ----------

    function pointerPath(pointer) {
        if (typeof pointer !== 'string') throw new Error('Path must be a string.');
        if (pointer === '') return [];
        if (pointer[0] !== '/') throw new Error('Invalid JSON Pointer: must start with "/".');
        return pointer.substring(1).split('/').map(function (s) { return s.replace(/~1/g, '/').replace(/~0/g, '~'); });
    }

    function jsonPatch(doc, patches) {
        var out = _.cloneDeep(doc);
        for (var n = 0; n < patches.length; n++) {
            var p = patches[n];
            var path = pointerPath(p.path);
            var from = p.from ? pointerPath(p.from) : undefined;
            switch (p.op) {
                case 'set': case 'assign': case 'add': case 'replace':
                    if (path[path.length - 1] === '-') {
                        var parent = _.get(out, path.slice(0, -1));
                        if (Array.isArray(parent)) parent.push(p.value);
                    } else {
                        _.set(out, path, p.value);
                    }
                    break;
                case 'remove':
                    _.unset(out, path);
                    break;
                case 'move': {
                    var moved = _.get(out, from);
                    if (moved !== undefined) { _.unset(out, from); _.set(out, path, moved); }
                    break;
                }
                case 'copy': {
                    var copied = _.get(out, from);
                    if (copied !== undefined) _.set(out, path, _.cloneDeep(copied));
                    break;
                }
                case 'test':
                    if (!_.isEqual(_.get(out, path), p.value)) return doc;
                    break;
            }
        }
        return out;
    }

    // ---------- 任务 ----------

    function Job(input) {
        var job = this;
        this.input = input;
        this.errors = [];
        this.logs = [];
        var v = input.variables || {};
        this.vars = {
            global: _.cloneDeep(v.global || {}),
            local: _.cloneDeep(v.local || {}),
            message: _.cloneDeep(v.message || {}),
            initial: {},
        };
        this.cache = {};
        this.activated = [];
        this.injected = {};
        this.defines = {};
        this.messages = (input.messages || []).map(function (m, id) {
            return { id: id, role: m.role, is_user: m.role === 'user', is_system: m.role === 'system', mes: m.text || '', name: m.name || '' };
        });
        // 当前楼层：生成时是最后一楼，显示渲染时是被渲染的那一楼。
        this.current = input.messageId == null ? this.messages.length - 1 : input.messageId;
        this.entries = (input.entries || []).map(function (e) {
            return Object.assign({ world: input.world || '', comment: '', content: '', key: [], keysecondary: [], constant: false, disable: false }, e);
        });
        this.console = {
            log: function () { job.log('log', arguments); },
            info: function () { job.log('info', arguments); },
            debug: function () {},
            warn: function () { job.log('warn', arguments); },
            error: function () { job.log('error', arguments); },
        };
    }

    Job.prototype.log = function (level, args) {
        if (this.logs.length >= 50) return;
        this.logs.push(level + ': ' + Array.prototype.map.call(args, function (a) {
            if (typeof a === 'string') return a;
            try { return JSON.stringify(a); } catch (e) { return String(a); }
        }).join(' '));
    };

    Job.prototype.recache = function () {
        this.cache = _.cloneDeep(Object.assign({}, this.vars.global, this.vars.initial, this.vars.local, this.vars.message));
    };

    Job.prototype.macros = function (text) {
        var input = this.input;
        return String(text == null ? '' : text)
            .replace(/\{\{user\}\}|<user>/gi, input.userName || '')
            .replace(/\{\{char\}\}|<(?:char|bot)>/gi, input.charName || '');
    };

    // ----- 变量（语义见上游 variables.ts） -----

    function convertOptions(options) {
        if (typeof options === 'string') {
            switch (options) {
                case 'old': case 'new': case 'fullcache': return { results: options };
                case 'nx': case 'xx': case 'nxs': case 'xxs': case 'n': return { flags: options };
                case 'cache': case 'global': case 'local': case 'message': case 'initial':
                    return { scope: options, inscope: options, outscope: options };
            }
        }
        if (typeof options === 'boolean') return { dryRun: options };
        return options || {};
    }

    function vget(obj, key, defaults) { return key == null ? obj : _.get(obj, key, defaults); }
    function vset(obj, key, value) { if (key == null) Object.assign(obj, value); else _.set(obj, key, value); }
    function vunset(obj, key) {
        if (key == null) Object.keys(obj).forEach(function (k) { delete obj[k]; });
        else _.unset(obj, key);
    }
    function vhas(obj, key) { return key == null ? Object.keys(obj).length > 0 : _.has(obj, key); }

    // withMsg 只支持指向当前楼层；其他楼层的变量不在这次任务里。
    Job.prototype.targetsCurrent = function (withMsg) {
        if (!withMsg) return true;
        var last = this.current;
        if (withMsg.id !== undefined) return (withMsg.id < 0 ? this.messages.length + withMsg.id : withMsg.id) === last;
        if (withMsg.role !== undefined) {
            var m = this.messages[last];
            return !!m && (withMsg.role === 'any' || withMsg.role === m.role || (withMsg.role === 'assistant' && !m.is_user && !m.is_system));
        }
        return true;
    };

    Job.prototype.scopeObject = function (scope) {
        switch (scope) {
            case 'global': return this.vars.global;
            case 'local': return this.vars.local;
            case 'message': return this.vars.message;
            case 'initial': return this.vars.initial;
        }
        return null;
    };

    Job.prototype.setvar = function (key, value, options) {
        options = convertOptions(options);
        var flags = options.flags, results = options.results, merge = options.merge, index = options.index;
        var scope = options.scope || 'message';
        var oldValue, newValue = value;
        var target = (scope === 'message' && !this.targetsCurrent(options.withMsg)) ? undefined : this.scopeObject(scope);
        if (scope === 'message' && target === undefined) {
            this.errors.push('setvar: 不支持写入其他楼层的变量 ' + key);
            return undefined;
        }
        var job = this;
        var mergeValue = function (old) {
            if ((old === undefined || Array.isArray(old)) && Array.isArray(value)) return _.concat(old || [], value);
            return _.mergeWith(_.cloneDeep(old || {}), value, function (d, s) { return Array.isArray(s) ? s : undefined; });
        };

        if (index != null) {
            var data = JSON.parse(vget(this.cache, key, '{}') || '{}');
            var idx = Number(index);
            idx = Number.isNaN(idx) ? index : idx;
            if (flags === 'nx' && _.has(data, idx)) return undefined;
            if (flags === 'xx' && !_.has(data, idx)) return undefined;
            if (flags === 'nxs' && this.getvar(key, options) !== undefined) return undefined;
            if (flags === 'xxs' && this.getvar(key, options) === undefined) return undefined;
            if (results === 'old' || merge) oldValue = _.get(data, idx);
            if (merge) newValue = mergeValue(oldValue);
            var write = function (obj) {
                var d = JSON.parse(vget(obj, key, '{}') || '{}');
                if (newValue === undefined) _.unset(d, idx); else _.set(d, idx, newValue);
                vset(obj, key, JSON.stringify(d));
            };
            write(this.cache);
            if (target) write(target);
        } else {
            if (flags === 'nx' && vhas(this.cache, key)) return undefined;
            if (flags === 'xx' && !vhas(this.cache, key)) return undefined;
            if (flags === 'nxs' && this.getvar(key, options) !== undefined) return undefined;
            if (flags === 'xxs' && this.getvar(key, options) === undefined) return undefined;
            if (results === 'old' || merge) oldValue = vget(this.cache, key);
            if (merge) newValue = mergeValue(oldValue);
            [this.cache, target].forEach(function (obj) {
                if (!obj) return;
                if (newValue === undefined) vunset(obj, key);
                else vset(obj, key, obj === job.cache ? newValue : _.cloneDeep(newValue));
            });
        }
        this.cache._modify_id = (this.cache._modify_id || 0) + 1;
        if (results === 'old') return oldValue;
        if (results === 'fullcache') return this.cache;
        return newValue;
    };

    Job.prototype.getvar = function (key, options) {
        options = convertOptions(options);
        var scope = options.scope || 'cache';
        var defaults = options.defaults;
        var source = this.cache;
        if (scope === 'message' && options.withMsg && !this.targetsCurrent(options.withMsg)) return defaults;
        if (scope === 'global' || scope === 'local' || scope === 'initial') source = this.scopeObject(scope);
        if (options.index != null) {
            var data = JSON.parse(vget(source, key, '{}') || '{}');
            var idx = Number(options.index);
            return _.get(data, Number.isNaN(idx) ? options.index : idx, defaults);
        }
        var result = vget(source, key, defaults);
        return options.clone ? _.cloneDeep(result) : result;
    };

    Job.prototype.incvar = function (key, value, options) {
        if (value === undefined) value = 1;
        options = convertOptions(options);
        var flags = options.flags;
        var read = { index: options.index, withMsg: options.withMsg, scope: options.inscope };
        if ((flags === 'nx' && !vhas(this.cache, key)) ||
            (flags === 'xx' && vhas(this.cache, key)) ||
            (flags === 'nxs' && this.getvar(key, read) === undefined) ||
            (flags === 'xxs' && this.getvar(key, read) !== undefined) ||
            flags === 'n' || flags === undefined) {
            var val = this.getvar(key, Object.assign({}, read, { defaults: options.defaults || 0 })) + value;
            if (options.min != null) val = Math.max(val, options.min);
            if (options.max != null) val = Math.min(val, options.max);
            return this.setvar(key, val, { index: options.index, results: options.results, withMsg: options.withMsg, scope: options.outscope, flags: 'n' });
        }
        return undefined;
    };

    Job.prototype.delvar = function (key, index, options) {
        if (index != null && typeof index === 'object' && options === undefined) { options = index; index = undefined; }
        if (index == null) return this.setvar(key, undefined, options);
        var variable = this.getvar(key, convertOptions(options));
        if (Array.isArray(variable)) {
            var at = variable.indexOf(index);
            if (at !== -1) { variable = variable.slice(); variable.splice(at, 1); return this.setvar(key, variable, options); }
        } else if (_.isPlainObject(variable)) {
            variable = Object.assign({}, variable);
            delete variable[String(index)];
            return this.setvar(key, variable, options);
        } else if (typeof variable === 'string' && typeof index === 'string') {
            var pos = variable.indexOf(index);
            if (pos !== -1) return this.setvar(key, variable.slice(0, pos) + variable.slice(pos + index.length), options);
        }
        return undefined;
    };

    Job.prototype.insvar = function (key, value, index, options) {
        options = convertOptions(options);
        var variable = _.cloneDeep(this.getvar(key, options));
        if (Array.isArray(variable)) {
            if (index == null) variable.push(value);
            else variable.splice(Number(index) < 0 ? variable.length + Number(index) : Number(index), 0, value);
            return this.setvar(key, variable, options);
        }
        if (_.isPlainObject(variable) && index != null) {
            var exists = Object.prototype.hasOwnProperty.call(variable, String(index));
            if (options.flags && options.flags.includes('nx') && exists) return undefined;
            if (options.flags && options.flags.includes('xx') && !exists) return undefined;
            variable[String(index)] = value;
            return this.setvar(key, variable, options);
        }
        if (typeof variable === 'string') {
            var text = String(value);
            if (index == null) variable += text;
            else if (typeof index === 'string') {
                var pos = variable.indexOf(index);
                if (pos !== -1) variable = variable.slice(0, pos) + text + variable.slice(pos + text.length);
            } else {
                var at = Number(index) < 0 ? variable.length + Number(index) : Number(index);
                variable = variable.slice(0, at) + text + variable.slice(at);
            }
            return this.setvar(key, variable, options);
        }
        return undefined;
    };

    // ----- 聊天记录 -----

    Job.prototype.byRole = function (role) {
        return this.messages.filter(function (m) {
            return !role || (role === 'user' && m.is_user) || (role === 'system' && m.is_system) || (role === 'assistant' && !m.is_user && !m.is_system);
        });
    };

    Job.prototype.getChatMessage = function (idx, role) {
        var list = this.byRole(role);
        var m = list[idx > -1 ? idx : list.length + idx];
        return m ? this.macros(m.mes) : '';
    };

    Job.prototype.getChatMessages = function (startOrCount, endOrRole, role) {
        var job = this;
        if (startOrCount === undefined) startOrCount = this.messages.length;
        var list;
        if (endOrRole == null) list = startOrCount > 0 ? this.messages.slice(0, startOrCount) : startOrCount < 0 ? this.messages.slice(startOrCount) : [];
        else if (typeof endOrRole === 'string') {
            var filtered = this.byRole(endOrRole);
            list = startOrCount > 0 ? filtered.slice(0, startOrCount) : startOrCount < 0 ? filtered.slice(startOrCount) : [];
        } else {
            list = startOrCount !== 0 ? this.byRole(role).slice(startOrCount, endOrRole) : [];
        }
        return list.map(function (m) { return job.macros(m.mes); });
    };

    Job.prototype.matchChatMessages = function (pattern, options) {
        options = options || {};
        var messages = this.getChatMessages(options.start == null ? -2 : options.start, options.end, options.role);
        var patterns = Array.isArray(pattern) ? pattern : [pattern];
        return messages.some(function (x) {
            return options.and ? patterns.every(function (p) { return x.match(p); }) : patterns.some(function (p) { return x.match(p); });
        });
    };

    // ----- 世界书 -----

    Job.prototype.findEntry = function (name, title) {
        if (title == null) { title = name; }
        for (var n = 0; n < this.entries.length; n++) {
            var e = this.entries[n];
            if (e.comment === title || e.uid === title) return e;
            if (typeof title === 'string' || title instanceof RegExp) {
                try { if (e.comment.match(title)) return e; } catch (err) { /* 无效正则 */ }
            }
        }
        return null;
    };

    Job.prototype.activate = function (world, uid, force) {
        var entry = this.findEntry(world, typeof uid === 'boolean' ? undefined : uid);
        if (entry && this.activated.indexOf(entry.uid) === -1) this.activated.push(entry.uid);
        return entry;
    };

    Job.prototype.selectActivatedEntries = function (entries, keywords, condition) {
        condition = condition || {};
        var text = Array.isArray(keywords) ? keywords.join('\n') : String(keywords || '');
        var lower = text.toLowerCase();
        var match = function (key) {
            var m = /^\/(.+)\/([a-z]*)$/.exec(key);
            if (m) { try { return new RegExp(m[1], m[2]).test(text); } catch (e) { return false; } }
            return lower.includes(String(key).toLowerCase());
        };
        return (entries || []).filter(function (e) {
            if (e.disable && !condition.withDisabled) return false;
            if (e.constant && condition.withConstant !== false) return true;
            return (e.key || []).some(match);
        });
    };

    Job.prototype.enabledEntries = function () {
        return this.entries.filter(isEnabled);
    };

    // ----- 注入 -----

    Job.prototype.injectPrompt = function (key, prompt, order, sticky, uid) {
        if (!this.injected[key]) this.injected[key] = {};
        uid = uid || (key + '#' + prompt);
        this.injected[key][uid] = { prompt: prompt, order: order === undefined ? 100 : order };
    };

    Job.prototype.promptsInjected = function (key, postprocess) {
        var inner = this.injected[key];
        if (!inner) return '';
        var text = Object.keys(inner).map(function (k) { return inner[k]; })
            .sort(function (a, b) { return a.order - b.order; })
            .map(function (p) { return p.prompt; }).join('\n');
        (postprocess || []).forEach(function (pp) { text = text.replace(pp.search, pp.replace); });
        return text;
    };

    // 和上游的 outlet 一样：先放占位符，全部模板跑完再填，注入和读取的先后顺序就无所谓了。
    Job.prototype.applyOutlets = function (text) {
        var job = this;
        for (var n = 0; n < 5 && text.includes('{{outletPromptsInjected:'); n++) {
            text = text.replace(/\{\{outletPromptsInjected:(.+?)\}\}/g, function (m, key) { return job.promptsInjected(key); });
        }
        return text;
    };

    // ----- 上下文 -----

    Job.prototype.context = function (extra) {
        var job = this;
        var input = this.input;
        var card = input.card || {};
        var messages = this.messages;
        var lastIndex = function (pred) { for (var n = messages.length - 1; n >= 0; n--) if (pred(messages[n])) return n; return -1; };
        var isChar = function (m) { return !m.is_user && !m.is_system; };
        var ctx = {
            _: _,
            console: this.console,
            userName: input.userName || '',
            charName: input.charName || '',
            assistantName: input.charName || '',
            characterId: 0,
            charLoreBook: input.world || '',
            chatId: input.chatId || '',
            model: input.model || '',
            runType: input.runType || 'generate',
            generateType: input.generateType || 'normal',
            faker: undefined,
            SillyTavern: { chat: messages, name1: input.userName || '', name2: input.charName || '' },
            lastUserMessageId: lastIndex(function (m) { return m.is_user; }),
            lastCharMessageId: lastIndex(isChar),
            lastMessageId: messages.length - 1,
        };
        if (ctx.runType === 'render') {
            var current = messages[this.current] || {};
            Object.assign(ctx, {
                message_id: this.current, swipe_id: 0, is_last: this.current >= messages.length - 1,
                is_user: !!current.is_user, is_system: !!current.is_system, name: current.name || '', isDryRun: true,
            });
        }
        ctx.lastUserMessage = ctx.lastUserMessageId >= 0 ? messages[ctx.lastUserMessageId].mes : '';
        ctx.lastCharMessage = ctx.lastCharMessageId >= 0 ? messages[ctx.lastCharMessageId].mes : '';
        Object.defineProperty(ctx, 'variables', { get: function () { return job.cache; }, enumerable: true, configurable: true });

        var renderWith = function (content, data, where) {
            return job.render(content, _.merge(ctx, data || {}), where);
        };
        var charDefine = function () {
            var example = String(card.mes_example || '').trim();
            if (example.startsWith('<START>')) example = example.slice(7).trim();
            example = example.replace('<START>', '```\n```');
            if (example && example.includes('```')) example += '\n```';
            return {
                name: card.name || input.charName || '', description: card.description || '', personality: card.personality || '',
                scenario: card.scenario || '', first_message: card.first_mes || '', message_example: example,
                creator_notes: card.creator_notes || '', system_prompt: card.system_prompt || '',
                post_history_instructions: card.post_history_instructions || '', alternate_greetings: card.alternate_greetings || [],
                depth_prompt: card.depth_prompt || '', creator: card.creator || '',
            };
        };

        var fns = {
            getwi: function (worldOrEntry, entryOrData, data) {
                var entry;
                if (entryOrData === undefined || _.isPlainObject(entryOrData)) { entry = job.findEntry(worldOrEntry); data = entryOrData; }
                else entry = job.findEntry(worldOrEntry, entryOrData);
                if (!entry) { job.console.warn('worldinfo ' + worldOrEntry + ' not found'); return Promise.resolve(''); }
                return renderWith(job.macros(parseDecorators(entry.content)[1]), _.merge({}, data || {}, { world_info: entry }), entry.comment);
            },
            getchr: function (name, template, data) {
                if (name != null && name !== '' && name !== (card.name || input.charName)) {
                    var regex = name instanceof RegExp ? name : null;
                    if (!regex || !regex.test(card.name || '')) return Promise.resolve('');
                }
                var defs = charDefine();
                return renderWith(template || DEFAULT_CHAR_DEFINE, _.merge({}, data || {}, defs, { chara_name: defs.name }), 'getchar')
                    .then(function (text) { return job.macros(text); });
            },
            getprp: function () { return Promise.resolve(''); },
            getqr: function () { return Promise.resolve(''); },
            define: function (name, value, merge) {
                var old = _.get(job.defines, name);
                if (merge) {
                    if ((old === undefined || Array.isArray(old)) && Array.isArray(value)) value = _.concat(old || [], value);
                    else if ((old === undefined || _.isPlainObject(old)) && _.isPlainObject(value)) {
                        value = _.mergeWith(old || {}, value, function (d, s) { return Array.isArray(s) ? s : undefined; });
                    }
                }
                _.set(job.defines, name, value);
                _.set(ctx, name, value);
                return old;
            },
            setvar: function (k, v, o) { return job.setvar(k, v, o); },
            getvar: function (k, o) { return job.getvar(k, o); },
            incvar: function (k, v, o) { return job.incvar(k, v, o); },
            decvar: function (k, v, o) { return job.incvar(k, -(v === undefined ? 1 : v), o); },
            delvar: function (k, i, o) { return job.delvar(k, i, o); },
            insvar: function (k, v, i, o) { return job.insvar(k, v, i, o); },
            patchVariables: function (key, change, options) {
                var doc = job.getvar(key, options);
                return job.setvar(key, jsonPatch(doc, typeof change === 'string' ? parseJSON(change) : change), options);
            },
            findVariables: function (key) {
                return key == null || vget(job.vars.message, key, null) != null ? job.vars.message : job.vars.initial;
            },
            evalTemplate: function (content, data) { return renderWith(content, data, 'evalTemplate'); },
            activewi: function (world, uid, force) { return Promise.resolve(job.activate(world, uid, force)); },
            activateWorldInfoByKeywords: function (keywords, condition) {
                var hits = job.selectActivatedEntries(job.enabledEntries(), keywords, condition);
                hits.forEach(function (e) { job.activate(e.uid); });
                return Promise.resolve(hits);
            },
            getEnabledWorldInfoEntries: function () { return Promise.resolve(job.enabledEntries()); },
            getWorldInfoData: function () { return Promise.resolve(job.entries); },
            selectActivatedEntries: function (entries, keywords, condition) { return job.selectActivatedEntries(entries, keywords, condition); },
            getEnabledLoreBooks: function () { return input.world ? [input.world] : []; },
            getCharaData: function () { return Object.assign({ data: charDefine() }, charDefine()); },
            getChatMessage: function (i, r) { return job.getChatMessage(i, r); },
            getChatMessages: function (a, b, c) { return job.getChatMessages(a, b, c); },
            matchChatMessages: function (p, o) { return job.matchChatMessages(p, o); },
            injectPrompt: function (key, prompt, order, sticky, uid) { job.injectPrompt(key, prompt, order, sticky, uid); },
            getPromptsInjected: function (key, postprocess) {
                return postprocess && postprocess.length ? job.promptsInjected(key, postprocess) : '{{outletPromptsInjected:' + key + '}}';
            },
            hasPromptsInjected: function (key) { return !!job.injected[key]; },
            jsonPatch: jsonPatch,
            parseJSON: parseJSON,
            execute: function () { return Promise.resolve(''); },
            activateRegex: function () {},
            setVariableSchema: function () {},
        };
        var scoped = function (fn, scopeKey, argIndex) {
            return function () {
                var args = Array.prototype.slice.call(arguments);
                var options = convertOptions(args[argIndex]);
                args[argIndex] = Object.assign({}, options, scopeKey);
                return fn.apply(null, args);
            };
        };
        ['Local', 'Global', 'Message'].forEach(function (name) {
            var scope = name.toLowerCase();
            fns['set' + name + 'Var'] = scoped(fns.setvar, { scope: scope }, 2);
            fns['get' + name + 'Var'] = scoped(fns.getvar, { scope: scope }, 1);
            fns['inc' + name + 'Var'] = scoped(fns.incvar, { outscope: scope }, 2);
            fns['dec' + name + 'Var'] = scoped(fns.decvar, { outscope: scope }, 2);
            fns['del' + name + 'Var'] = function (k, o) { return fns.delvar(k, undefined, Object.assign({}, convertOptions(o), { scope: scope })); };
            fns['insert' + name + 'Var'] = scoped(fns.insvar, { scope: scope }, 3);
        });
        fns.getWorldInfo = fns.getwi;
        fns.getchar = fns.getChara = fns.getchr;
        fns.getpreset = fns.getPresetPrompt = fns.getprp;
        fns.getQuickReply = fns.getqr;
        fns.activateWorldInfo = fns.activewi;
        fns.getCharData = fns.getCharaData;

        Object.assign(ctx, fns, _.cloneDeep(this.defines), extra || {});
        return ctx;
    };

    // ejs 给每个 <% %> 块的代码前加「; 」，块之间的文字变成 __append(...)：
    // `<% } %>` 和下一块 `<% catch (e) { %>`（或 finally / else）分开写时就拼成 `}; catch`，
    // V8 报 Unexpected token 'catch' / Missing catch or finally after try，整条降级成静态文字。
    // 两块之间只有空白时并成一块（JS 在 } 和 catch 之间本来也输出不了东西）。不动 ejs.js 本身。
    var SPLIT_CLAUSE = /\}\s*[_-]?%>\s*<%_?(?=\s*(?:catch|finally|else)\b)/g;
    function joinClauses(content) {
        return content.replace(SPLIT_CLAUSE, '} ');
    }

    // 编译缓存（LRU 200 条）：按模板源码复用已编译函数，避免复杂 EJS 卡片每次重编译。
    var _compiledCache = new Map();
    var _COMPILED_CACHE_MAX = 200;

    function compileTemplate(content) {
        var cached = _compiledCache.get(content);
        if (cached) return cached;
        var fn = ejs.compile(joinClauses(content), { async: true, outputFunctionName: 'print', _with: true, localsName: 'locals', client: true });
        if (_compiledCache.size >= _COMPILED_CACHE_MAX) {
            var oldestKey = _compiledCache.keys().next().value;
            if (oldestKey !== undefined) _compiledCache.delete(oldestKey);
        }
        _compiledCache.set(content, fn);
        return fn;
    }

    Job.prototype.render = function (content, data, where) {
        if (typeof content !== 'string' || !content.includes('<%')) return Promise.resolve(content);
        return Promise.resolve().then(function () {
            var fn = compileTemplate(content);
            return fn.call(data, data, function (s) { return s; }, function () { return { template: '' }; }, function (err) { throw err; });
        }).catch(function (err) {
            if (err && typeof err === 'object' && !err.where) err.where = where;
            throw err;
        });
    };

    Job.prototype.loadInitialVariables = function () {
        var job = this;
        var ctx = this.context({ runType: 'preparation' });
        var tasks = this.entries.filter(function (e) {
            if (!isEnabled(e)) return false;
            return decoratorNames(e).indexOf('@@initial_variables') !== -1 || (e.comment || '').startsWith('[InitialVariables]');
        }).map(function (e) {
            var where = '[InitialVariables] ' + (e.comment || e.uid);
            return job.render(job.macros(parseDecorators(e.content)[1]), ctx, where).then(function (text) {
                var data = parseJSON(text);
                if (!_.isPlainObject(data)) throw new Error('初始变量不是对象');
                _.mergeWith(job.vars.initial, data, function (d, s) { return Array.isArray(s) ? s : undefined; });
            }).catch(function (err) {
                job.errors.push(where + ': ' + (err && err.message || err));
            });
        });
        return Promise.all(tasks);
    };

    Job.prototype.hooks = function (ctx, decorator, comment, content) {
        var job = this;
        var entries = this.selectActivatedEntries(this.entries.filter(function (e) {
            return isEnabled(e) && (decoratorNames(e).indexOf(decorator) !== -1 || (e.comment || '').startsWith(comment));
        }), content, { withDisabled: true });
        var text = '';
        var chain = Promise.resolve();
        entries.forEach(function (e) {
            chain = chain.then(function () {
                return job.render(job.macros(parseDecorators(e.content)[1]), _.merge(ctx, { world_info: e }), e.comment).then(function (out) {
                    text += out;
                }, function (err) {
                    job.errors.push((e.comment || e.uid) + ': ' + (err && err.message || err));
                });
            });
        });
        return chain.then(function () { return text; });
    };

    Job.prototype.run = function () {
        var job = this;
        var outputs = {};
        var templates = this.input.templates || [];
        return this.loadInitialVariables().then(function () {
            var chain = Promise.resolve();
            var rendering = job.input.runType === 'render';
            templates.forEach(function (t) {
                chain = chain.then(function () {
                    if (!rendering && (typeof t.text !== 'string' || !t.text.includes('<%'))) { outputs[t.id] = t.text; return; }
                    job.recache();
                    var ctx = job.context();
                    var body = job.render(t.text, ctx, t.id).catch(function (err) {
                        job.errors.push(t.id + ': ' + (err && err.message || err));
                        return t.text;
                    });
                    if (!rendering) return body.then(function (text) { outputs[t.id] = text; });
                    // 显示渲染：[RENDER:BEFORE] 只看常驻条目，[RENDER:AFTER] 用渲染结果做关键词。
                    var before;
                    return job.hooks(ctx, '@@render_before', '[RENDER:BEFORE]', '').then(function (text) {
                        before = text;
                        return body;
                    }).then(function (text) {
                        return job.hooks(ctx, '@@render_after', '[RENDER:AFTER]', text).then(function (after) {
                            outputs[t.id] = before + text + after;
                        });
                    });
                });
            });
            return chain;
        }).then(function () {
            Object.keys(outputs).forEach(function (id) {
                if (typeof outputs[id] === 'string') outputs[id] = job.applyOutlets(outputs[id]);
            });
            return {
                outputs: outputs,
                errors: job.errors,
                logs: job.logs,
                activated: job.activated,
                variables: { global: job.vars.global, local: job.vars.local, message: job.vars.message },
                initial: job.vars.initial,
            };
        });
    };

    root.GoRPTemplate = {
        run: function (json) {
            return new Job(JSON.parse(json)).run().then(function (out) { return JSON.stringify(out); });
        },
        parseYaml: parseYaml,
        parseDecorators: parseDecorators,
        isSpecialEntry: isSpecialEntry,
    };
})(this);
