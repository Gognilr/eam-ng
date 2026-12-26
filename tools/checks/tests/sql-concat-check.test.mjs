import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../sql-concat-check.mjs';
import { BASE_CONFIG, JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

const MAPPER_XML = 'server/src/main/resources/mapper/demo/DemoRequestMapper.xml';

test('历史分片重试的起点和批量上限必须绑定，查询两端的动态拼接都拒绝', () => {
  const file = JAVA_MAIN + '/file/app/FileMaintenanceService.java';
  const r = run(makeRepo({
    [file]: [
      'String bound = "select file_id from sys.file_upload where file_id > ? order by file_id limit ?";',
      'String cursor = "select file_id from sys.file_upload where file_id > " + after;',
      'String batch = prefix + " order by file_id limit " + size;',
    ].join('\n'),
  }));
  assert.deepEqual([...new Set(r.errors.map((e) => e.line))], [2, 3]);
});

test('参数绑定、白名单中的排序表达式、@Value 中的 ${} 都允许', () => {
  const config = { ...BASE_CONFIG, sqlConcat: { whitelist: [{ path: 'server/src/main/resources/mapper/**', expr: 'orderBySql' }] } };
  const r = run(makeRepo({
    [MAPPER_XML]: '<select id="search">select * from demo.demo_request where status = #{q.status} order by ${orderBySql}</select>',
    [`${JAVA_MAIN}/demo/infra/DemoRequestMapper.java`]: [
      'import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;',
      'interface DemoRequestMapper {',
      '  @Select("select count(*) from demo.demo_request where doc_no = #{docNo}") int countByDocNo(String docNo);',
      '  default void x(QueryWrapper<?> w, String v) { w.apply("doc_no = {0}", v).last("limit 1"); }',
      '}',
    ].join('\n'),
    [`${JAVA_MAIN}/file/FileProperties.java`]: 'class FileProperties { @Value("${eam.file.temp-dir}") String dir; String msg = "文件" + name; }',
  }, config));
  assert.deepEqual(messages(r), []);
});

test('XML 与注解中的 ${}', () => {
  const r = run(makeRepo({
    [MAPPER_XML]: '<select id="search">\nselect * from demo.demo_request where title like \'%${q}%\'\n</select>',
    [`${JAVA_MAIN}/demo/infra/DemoRequestMapper.java`]: 'interface M {\n  @Select("select * from demo.demo_request order by ${col}") List<X> list(String col);\n}',
  }));
  const m = messages(r).join('\n');
  assert.match(m, /DemoRequestMapper\.xml:2 .*\$\{q\}/);
  assert.match(m, /DemoRequestMapper\.java:2 .*@Select 中使用了 \$\{col\}/);
});

test('字符串拼接和格式化生成 SQL', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/infra/Raw.java`]: [
      'class Raw {',
      '  String a = "select * from demo.demo_request where id = " + id;',
      '  String b = base + " order by " + col;',
      '  String c = String.format("delete from demo.x where id = %s", id);',
      '}',
    ].join('\n'),
  }));
  const m = messages(r).join('\n');
  assert.match(m, /Raw\.java:2 .*拼接/);
  assert.match(m, /Raw\.java:3 .*拼接/);
  assert.match(m, /Raw\.java:4 .*格式化/);
});

test('条件构造器的原生 SQL 片段不是字面量', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/infra/Q.java`]: [
      'import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;',
      'class Q { void x(QueryWrapper<?> w, String s) {',
      '  w.apply(s);',
      '  w.last("limit " + s);',
      '} }',
    ].join('\n'),
  }));
  const m = messages(r).join('\n');
  assert.match(m, /Q\.java:3 .*\.apply/);
  assert.match(m, /Q\.java:4 .*\.last/);
});
