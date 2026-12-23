/**
 * @neri 1
 * @id starter.blank
 * @name 空白模组
 * @name:en Empty mod
 * @description 只有清单，从头写起
 * @description:en Just the header. Write the rest yourself
 * @color #7A8CA6
 * @icon M6 3H14L19 8V21H6ZM13.500 4.500V8.500H17.500Z
 * @result 装好以后什么都不会变，适合已经知道要写什么的人
 * @result:en Nothing changes yet. For people who already know what they want to write
 */

//zh 上面的注释是清单，写明模组叫什么、需要哪些权限。应用只读它就能知道这些，不用运行代码。
//en The comment above is the header. It says what the mod is called and which permissions it needs.
//zh 输入 neri. 看看能做什么，用到需要权限的接口时会提示你加上对应的权限。
//en Type neri. to see what is possible. When a call needs a permission, the editor offers to add it.

//zh TODO: 写你的功能
//en TODO: write your feature
console.log(`{{你好，这里是|Hello from}} ${neri.mod.name}`)
