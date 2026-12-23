import assert from "node:assert/strict"
import { test } from "node:test"
import { parseSalary } from "./salary.ts"

const cases = [
  ["3.5K", 3.5, 3.5, 12, 42000],
  ["3.5-5.5K", 3.5, 5.5, 12, 54000],
  ["3.5-5.5K·13薪", 3.5, 5.5, 13, 58500],
  ["3-5.5k", 3, 5.5, 12, 51000],
  ["3.25-5.5K", 3.25, 5.5, 12, 52500],
  ["约3.5-5.5K/月", 3.5, 5.5, 12, 54000],
  ["3-5K", 3, 5, 12, 48000],
  ["20-40K", 20, 40, 12, 360000],
  ["35-65K·16薪", 35, 65, 16, 800000],
  ["30K·15薪", 30, 30, 15, 450000],
  ["30-60K-13薪", 30, 60, 13, 585000],
]

for (const [raw, minK, maxK, months, annualTotal] of cases) {
  test(`parseSalary: ${raw}`, () => {
    assert.deepEqual(parseSalary(raw), {
      minK, maxK, months, medianK: (minK + maxK) / 2, annualTotal,
    })
  })
}

for (const raw of [undefined, "", "面议", "薪资面议", "3.5.5K"]) {
  test(`parseSalary rejects ${raw}`, () => {
    assert.equal(parseSalary(raw), undefined)
  })
}
