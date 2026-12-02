// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

enum CalibrationPattern {
    NONE(0),
    EYE_GRID(1),
    SIEMENS_STAR(2),
    CHECKERBOARD(3),
    EYE_POSITION(4);

    final int shaderValue;

    CalibrationPattern(int shaderValue) { this.shaderValue = shaderValue; }
}
