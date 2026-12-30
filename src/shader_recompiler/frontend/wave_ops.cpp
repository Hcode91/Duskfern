// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <algorithm>
#include <array>
#include <optional>
#include "shader_recompiler/frontend/wave_ops.h"

namespace Shader::Gcn {

namespace {

bool Same(const InstOperand& a, const InstOperand& b) {
    return a.field == b.field && a.code == b.code;
}

bool IsPlain(const InstOperand& a) {
    return !a.input_modifier.neg && !a.input_modifier.abs;
}

bool IsVgpr(const InstOperand& a) {
    return a.field == OperandField::VectorGPR && IsPlain(a);
}

bool IsZero(const InstOperand& a) {
    return a.field == OperandField::ConstZero;
}

// Value of an integer constant operand.
std::optional<s64> Constant(const InstOperand& a) {
    switch (a.field) {
    case OperandField::ConstZero:
        return 0;
    case OperandField::SignedConstIntPos:
        return s64(a.code) - SignedConstIntPosMin + 1;
    case OperandField::SignedConstIntNeg:
        return -s64(a.code) + SignedConstIntNegMin - 1;
    case OperandField::LiteralConst:
        return s64(a.code);
    default:
        return std::nullopt;
    }
}

bool IsDst(const GcnInst& inst, Opcode opcode, OperandField field) {
    return inst.opcode == opcode && inst.dst[0].field == field;
}

// v_sad_u32 total, a, 0, b (or with the operands in another order) is total = a + b.
bool IsSum(const GcnInst& inst, const InstOperand& total, const InstOperand& a,
           const InstOperand& b) {
    if (inst.opcode != Opcode::V_SAD_U32 || !Same(inst.dst[0], total)) {
        return false;
    }
    const auto& [s0, s1, s2, s3] = inst.src;
    const InstOperand* other = IsZero(s0) ? &s1 : (IsZero(s1) ? &s0 : nullptr);
    return other && ((Same(*other, a) && Same(s2, b)) || (Same(*other, b) && Same(s2, a)));
}

struct ScanStep {
    u16 swizzle;
    u32 exec;
};

constexpr std::array ScanSteps{
    ScanStep{30, 0xaaaaaaaa},  ScanStep{60, 0xcccccccc},  ScanStep{120, 0xf0f0f0f0},
    ScanStep{240, 0xff00ff00}, ScanStep{480, 0xffff0000},
};

// Replaces the running total that starts at insts[order[at]], if there is one.
bool ReplaceScan(std::vector<GcnInst>& insts, std::span<const size_t> order) {
    size_t pos = 0;
    const auto next = [&]() -> const GcnInst* {
        return pos < order.size() ? &insts[order[pos++]] : nullptr;
    };

    // s_orn2_saveexec_b64 saved, exec
    const GcnInst* inst = next();
    if (!inst || inst->opcode != Opcode::S_ORN2_SAVEEXEC_B64 ||
        inst->src[0].field != OperandField::ExecLo ||
        inst->dst[0].field != OperandField::ScalarGPR) {
        return false;
    }
    const InstOperand saved = inst->dst[0];
    // v_cndmask_b32 total, 0, value, saved
    inst = next();
    if (!inst || inst->opcode != Opcode::V_CNDMASK_B32 || !IsVgpr(inst->dst[0]) ||
        !IsZero(inst->src[0]) || !IsVgpr(inst->src[1]) || !Same(inst->src[2], saved)) {
        return false;
    }
    const InstOperand total = inst->dst[0];

    for (size_t i = 0; i < ScanSteps.size(); ++i) {
        // ds_swizzle_b32 part, total
        inst = next();
        if (!inst || inst->opcode != Opcode::DS_SWIZZLE_B32 || !Same(inst->src[0], total) ||
            (u32(inst->control.ds.offset1) << 8 | u32(inst->control.ds.offset0)) !=
                ScanSteps[i].swizzle) {
            return false;
        }
        const InstOperand part = inst->dst[0];
        if (Same(part, total)) {
            return false;
        }
        // s_mov_b32 exec_lo, mask (or s_bfm_b32 exec_lo, 16, 16)
        inst = next();
        if (!inst) {
            return false;
        }
        const auto src0 = Constant(inst->src[0]);
        const auto src1 = Constant(inst->src[1]);
        const bool is_mask =
            (IsDst(*inst, Opcode::S_MOV_B32, OperandField::ExecLo) && src0 &&
             u32(*src0) == ScanSteps[i].exec) ||
            (IsDst(*inst, Opcode::S_BFM_B32, OperandField::ExecLo) && src0 && src1 &&
             (((1u << (*src0 & 31)) - 1) << (*src1 & 31)) == ScanSteps[i].exec);
        if (!is_mask) {
            return false;
        }
        // s_mov_b32 exec_hi, exec_lo
        inst = next();
        if (!inst || !IsDst(*inst, Opcode::S_MOV_B32, OperandField::ExecHi) ||
            inst->src[0].field != OperandField::ExecLo) {
            return false;
        }
        // v_sad_u32 total, total, 0, part
        inst = next();
        if (!inst || !IsSum(*inst, total, total, part)) {
            return false;
        }
        // s_mov_b64 exec, -1
        if (i + 1 != ScanSteps.size()) {
            inst = next();
            if (!inst || !IsDst(*inst, Opcode::S_MOV_B64, OperandField::ExecLo) ||
                Constant(inst->src[0]) != -1) {
                return false;
            }
        }
    }
    // s_bfm_b64 exec, 32, 32
    inst = next();
    if (!inst || !IsDst(*inst, Opcode::S_BFM_B64, OperandField::ExecLo) ||
        Constant(inst->src[0]) != 32 || Constant(inst->src[1]) != 32) {
        return false;
    }
    // v_readlane_b32 half, total, 31
    inst = next();
    if (!inst || inst->opcode != Opcode::V_READLANE_B32 || !Same(inst->src[0], total) ||
        Constant(inst->src[1]) != 31) {
        return false;
    }
    const InstOperand half = inst->dst[0];
    // v_sad_u32 total, half, 0, total
    inst = next();
    if (!inst || !IsSum(*inst, total, half, total)) {
        return false;
    }
    // s_mov_b64 exec, saved
    inst = next();
    if (!inst || !IsDst(*inst, Opcode::S_MOV_B64, OperandField::ExecLo) ||
        !Same(inst->src[0], saved)) {
        return false;
    }

    // EXEC is saved without changing it, and the instructions in between keep their length, as
    // branches count on it.
    insts[order[0]].opcode = Opcode::S_MOV_B64;
    insts[order[1]].opcode = Opcode::WAVE_INCLUSIVE_ADD_U32;
    for (size_t i = 2; i + 1 < pos; ++i) {
        GcnInst& gone = insts[order[i]];
        gone.opcode = Opcode::S_NOP;
        gone.category = InstCategory::FlowControl;
    }
    return true;
}

} // Anonymous namespace

bool PrepareWaveOps(std::vector<GcnInst>& insts) {
    bool counts_threads = false;
    bool uses_mask_bits = false;
    std::vector<size_t> order;
    order.reserve(insts.size());
    for (size_t i = 0; i < insts.size(); ++i) {
        switch (insts[i].opcode) {
        case Opcode::S_WAITCNT:
        case Opcode::S_NOP:
            continue;
        case Opcode::DS_APPEND:
        case Opcode::DS_CONSUME:
        case Opcode::DS_ORDERED_COUNT:
            // These are translated to give each thread its own number already, which relies on
            // V_MBCNT adding nothing.
            return false;
        case Opcode::V_MBCNT_LO_U32_B32:
            counts_threads |= insts[i].src[0].field != OperandField::SignedConstIntNeg;
            break;
        case Opcode::S_BCNT1_I32_B32:
        case Opcode::S_BCNT1_I32_B64:
        case Opcode::S_FLBIT_I32_B64:
            uses_mask_bits = true;
            break;
        default:
            break;
        }
        order.push_back(i);
    }
    if (!counts_threads || !uses_mask_bits) {
        return false;
    }
    for (size_t at = 0; at < order.size(); ++at) {
        if (insts[order[at]].opcode == Opcode::S_ORN2_SAVEEXEC_B64) {
            ReplaceScan(insts, std::span{order}.subspan(at));
        }
    }
    return true;
}

} // namespace Shader::Gcn
