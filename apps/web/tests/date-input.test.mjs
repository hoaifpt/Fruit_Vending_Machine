import test from 'node:test'
import assert from 'node:assert/strict'
import {
  addMonths, dateInRange, formatDateText, joinDateTime, maskDateText, maskTimeText, monthGrid, parseDateText, parseTimeText,
  splitDateTime, TIME_CHOICES, vnToday,
} from '../src/lib/date-input.ts'

test('a typed date is read as dd/mm/yyyy; incomplete or unreal dates give nothing', () => {
  assert.equal(parseDateText('12/11/2026'), '2026-11-12')
  assert.equal(parseDateText('1/2/2026'), '2026-02-01')
  assert.equal(parseDateText('01-02-2026'), '2026-02-01')
  assert.equal(parseDateText('01.02.2026'), '2026-02-01')
  assert.equal(parseDateText('12112026'), '2026-11-12')
  assert.equal(parseDateText('29/02/2028'), '2028-02-29')
  for (const bad of ['', '12/11', '12/11/26', '31/02/2026', '29/02/2027', '00/01/2026', '12/13/2026', 'abc']) assert.equal(parseDateText(bad), null, bad)
  assert.equal(formatDateText('2026-11-12'), '12/11/2026')
  assert.equal(formatDateText(''), '')
})

test('typing digits only puts the separators in', () => {
  assert.equal(maskDateText('12'), '12')
  assert.equal(maskDateText('1211'), '12/11')
  assert.equal(maskDateText('12112026'), '12/11/2026')
  assert.equal(maskDateText('121120269'), '12/11/2026')
  assert.equal(maskDateText('1/2/2026'), '1/2/2026')
  assert.equal(maskDateText('1-2-2026'), '1/2/2026')
  assert.equal(maskTimeText('083'), '08:3')
  assert.equal(maskTimeText('0830'), '08:30')
  assert.equal(maskTimeText('8:30'), '8:30')
  assert.equal(maskTimeText('8h30'), '8:30')
  // Typed one key at a time: the text already holds the separator put in before.
  let text = ''
  for (const key of '10122026') text = maskDateText(text + key)
  assert.equal(text, '10/12/2026')
  text = ''
  for (const key of '0730') text = maskTimeText(text + key)
  assert.equal(text, '07:30')
  assert.equal(maskDateText('10/'), '10/')
  assert.equal(maskDateText('1//2'), '1/2')
})

test('a typed time is read in 24 hours', () => {
  assert.equal(parseTimeText('8:05'), '08:05')
  assert.equal(parseTimeText('0805'), '08:05')
  assert.equal(parseTimeText('17h30'), '17:30')
  assert.equal(parseTimeText('8h'), '08:00')
  assert.equal(parseTimeText('8'), '08:00')
  assert.equal(parseTimeText('23:59'), '23:59')
  for (const bad of ['', '24:00', '12:60', '8:5', 'x']) assert.equal(parseTimeText(bad), null, bad)
  assert.equal(TIME_CHOICES.length, 48)
  assert.equal(TIME_CHOICES[17], '08:30')
})

test('calendar grid starts on Monday and covers the month; ranges and parts', () => {
  const grid = monthGrid('2026-12-13')
  assert.equal(grid.length, 42)
  assert.equal(grid[0], '2026-11-30') // 01/12/2026 is a Tuesday
  assert.ok(grid.includes('2026-12-31'))
  assert.equal(addMonths('2026-12-31', 1), '2027-01-01')
  assert.equal(addMonths('2026-01-15', -1), '2025-12-01')
  assert.ok(dateInRange('2026-12-13', '2026-12-13', '2026-12-13'))
  assert.ok(!dateInRange('2026-12-12', '2026-12-13'))
  assert.deepEqual(splitDateTime('2026-12-13T08:30'), { date: '2026-12-13', time: '08:30' })
  assert.deepEqual(splitDateTime(''), { date: '', time: '' })
  assert.equal(joinDateTime('2026-12-13', ''), '')
  assert.equal(joinDateTime('2026-12-13', '08:30'), '2026-12-13T08:30')
  assert.equal(vnToday(Date.parse('2026-12-12T18:00:00Z')), '2026-12-13')
})
