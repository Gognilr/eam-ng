import assert from 'node:assert/strict';
import { test } from 'node:test';
import { interfaceMethods, run } from '../datascope-check.mjs';
import { JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

const GOOD_MAPPER = `
@Mapper
public interface DemoRequestMapper extends BaseMapper<DemoRequest> {
    @DataScope(docType = "DEMO_REQ", alias = "t")
    List<DemoRequestRow> search(@Param("q") DemoRequestQuery q, IPage<?> page);

    @NoDataScope(reason = "对象级校验内部使用，调用前已由 DataScopeChecker 判定")
    DemoRequest selectForUpdate(@Param("id") UUID id);

    int updateStatus(@Param("id") UUID id, @Param("status") String status);

    default List<DemoRequestRow> helper() { return List.of(); }
}`;

test('解析接口中的抽象方法', () => {
  assert.deepEqual(interfaceMethods(GOOD_MAPPER).map((m) => m.name), ['search', 'selectForUpdate', 'updateStatus']);
});

test('查询方法都有注解，app 层没有直接调用内置查询时通过', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/infra/DemoRequestMapper.java`]: GOOD_MAPPER,
    [`${JAVA_MAIN}/demo/app/DemoRequestQueryService.java`]: 'class S { Object f() { return mapper.search(q, page); } }',
  }));
  assert.deepEqual(messages(r), []);
});

test('查询方法缺少注解、docType 不合法、reason 为空', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/infra/BadMapper.java`]: [
      '@Mapper',
      'public interface BadMapper extends BaseMapper<X> {',
      '    List<X> listAll();',
      '    @DataScope(docType = "demo") List<X> findMine();',
      '    @NoDataScope(reason = "") long countAll();',
      '}',
    ].join('\n'),
  }));
  const m = messages(r).join('\n');
  assert.match(m, /BadMapper\.java:3 listAll：查询方法缺少/);
  assert.match(m, /BadMapper\.java:4 findMine：@DataScope 缺少合法的 docType/);
  assert.match(m, /BadMapper\.java:5 countAll：@NoDataScope 必须写明 reason/);
});

test('app、web 层直接调用内置列表查询', () => {
  const r = run(makeRepo({
    [`${JAVA_MAIN}/demo/app/Svc.java`]: [
      'class Svc {',
      '  Object a() { return demoRequestMapper.selectList(null); }',
      '  Object b() { return demoRequestMapper.selectPage(p, w); } // datascope-ok: 仅用于测试豁免标记',
      '}',
    ].join('\n'),
  }));
  const m = messages(r);
  assert.equal(m.length, 1);
  assert.match(m[0], /Svc\.java:2 .*selectList/);
});
