#! /bin/sh
set -e

#############
# FUNCTIONS #
#############

diagnostic()
{
    echo "$@" 1>&2;
}

fail()
{
    diagnostic "$1"
    exit 1
}

while [ $# -gt 0 ]; do
    case $1 in
        help|--help|-h)
            echo "Checks that the VLC sources are present. Nothing is downloaded."
            exit 0
            ;;
        -b)
            # kept for compatibility: the sources are always left untouched
            ;;
        *)
            fail "$0: Invalid option '$1'."
            ;;
    esac
    shift
done

####################
# Check VLC source #
####################

# Dan (2026-12-26): the modified sources are part of this repository. They are never downloaded or reset.
if [ ! -f "vlc/configure.ac" ]; then
    fail "VLC sources: not found in $(pwd -P)/vlc. Get the complete source code of Dan player."
fi
diagnostic "VLC sources: using the sources from this repository"
