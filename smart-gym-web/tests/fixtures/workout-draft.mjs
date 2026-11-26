/** 本地模拟草稿，仅用于页面/浏览器测试，不提交后端或模型。 */
export const exerciseNames = { 101: '徒手深蹲', 102: '跪姿俯卧撑', 103: '哑铃划船' }
export function workoutDraft() {
  return {
    name: '四周基础力量计划', goal: 'FAT_LOSS', durationWeeks: 4, trainingDaysPerWeek: 3,
    startsOn: '2026-11-23', endsOn: '2026-12-20',
    days: [
      { dayOfWeek: 1, title: '下肢与推力', estimatedMinutes: 40, notes: '先热身 5 分钟，训练后放松', exercises: [
        { exerciseId: 101, sets: 3, targetRepsMin: 10, targetRepsMax: 12, targetWeightKg: 0, restSeconds: 60, tempo: '3-1-1', notes: '保持躯干稳定，控制下降速度' },
        { exerciseId: 102, sets: 2, targetRepsMin: 8, targetRepsMax: 10, targetWeightKg: 0, restSeconds: 45, tempo: '2-0-1', notes: '保留两次余力' },
      ] },
      { dayOfWeek: 3, title: '拉力练习', estimatedMinutes: 35, notes: null, exercises: [
        { exerciseId: 103, sets: 4, targetRepsMin: 10, targetRepsMax: 10, targetWeightKg: 2.5, restSeconds: 75, tempo: '2-1-2', notes: '每侧完成目标次数' },
      ] },
      { dayOfWeek: 5, title: '巩固练习', estimatedMinutes: 30, notes: null, exercises: [
        { exerciseId: 101, sets: 2, targetRepsMin: 12, targetRepsMax: 12, targetWeightKg: null, restSeconds: 0, tempo: null, notes: null },
      ] },
    ],
  }
}
