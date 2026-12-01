// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

interface IMirrorRefresh {
    String readRate() = 1;
    boolean replaceRate(String expected, String replacement) = 2;
    void destroy() = 16777114;
}
