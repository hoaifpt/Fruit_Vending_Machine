// Foldable sidebar groups (src/admin/nav-groups.ts).
import test from 'node:test'
import assert from 'node:assert/strict'
import { groupOpen, parseFolded, toggleFolded } from '../src/admin/nav-groups.ts'

test('folded groups: stored list read safely, toggled by the header, the group of the open page always shows', () => {
  assert.deepEqual(parseFolded(null), [])
  assert.deepEqual(parseFolded('not json'), [])
  assert.deepEqual(parseFolded('{"a":1}'), [])
  assert.deepEqual(parseFolded('["Hệ thống", 3]'), ['Hệ thống'])
  assert.deepEqual(toggleFolded([], 'Bán hàng'), ['Bán hàng'])
  assert.deepEqual(toggleFolded(['Bán hàng', 'Hệ thống'], 'Bán hàng'), ['Hệ thống'])
  assert.equal(groupOpen('Bán hàng', ['Bán hàng'], 'Theo dõi'), false)
  assert.equal(groupOpen('Bán hàng', ['Bán hàng'], 'Bán hàng'), true, 'the open page is never hidden')
  assert.equal(groupOpen('Theo dõi', ['Bán hàng'], undefined), true)
})
