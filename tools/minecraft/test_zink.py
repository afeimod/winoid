#!/usr/bin/env python3
"""Run the current direct Mesa KGSL/Zink loading, GL and GLSL regression.

The old VTEST transport is retired. See test_mesa_reference.py for the fixture
and --hardware validation boundaries.
"""
from test_mesa_reference import main

if __name__ == '__main__':
    main()
