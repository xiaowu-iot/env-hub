/**
 * 「每次读取都重新生成」的数组和对象，给带翻译文案的字典用。
 *
 * 字典常量在模块加载时只执行一次，直接把翻译结果存进去，切换语言就不会变。
 * 这里把构造函数包成 Proxy：每次读取（取下标、遍历、`.length`、`Object.entries`……）都重新调用 `build()`，
 * `build()` 里的 `t()` 会读取当前语言，所以模板、computed 里用到它们时能随语言切换重新渲染。
 * 对调用方来说它们和普通数组 / 对象一样，导出名和用法都不用改。
 */

/** 只读数组：下标、遍历、find、map 等都按当前语言重新生成 */
export function lazyArray<T>(build: () => T[]): T[] {
  return new Proxy([] as T[], {
    get: (_, key) => Reflect.get(build(), key),
    has: (_, key) => Reflect.has(build(), key),
    ownKeys: () => Reflect.ownKeys(build()),
    getOwnPropertyDescriptor: (_, key) => {
      const d = Reflect.getOwnPropertyDescriptor(build(), key)
      // 数组的 length 在目标对象上是不可配置的，代理返回的描述必须和目标一致
      if (d && key === 'length') return Reflect.getOwnPropertyDescriptor([], key)
      return d
    },
  })
}

/** 只读对象：取属性、`for in`、`Object.keys / entries` 都按当前语言重新生成 */
export function lazyRecord<T extends object>(build: () => T): T {
  return new Proxy({} as T, {
    get: (_, key) => Reflect.get(build(), key),
    has: (_, key) => Reflect.has(build(), key),
    ownKeys: () => Reflect.ownKeys(build()),
    getOwnPropertyDescriptor: (_, key) => Reflect.getOwnPropertyDescriptor(build(), key),
  })
}
