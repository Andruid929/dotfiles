package net.druidlabs.dotfiles.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Locale;

/**
 * Checks the saved form of keys on what users really type and the filenames {@code save} makes keys from, since a
 * typed key and a saved key must come out the same for the dotfile to be found.
 */
class KeyUtilTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            .bashrc            | bashrc
            .tmux.conf         | tmux_conf
            tmux.conf          | tmux_conf
            init.vim           | init_vim
            init.lua           | init_lua
            config.fish        | config_fish
            .gitconfig         | gitconfig
            Makefile           | makefile
            .env.local         | env_local
            settings.json.bak  | settings_json_bak
            """)
    void normalise_shouldMakeTheKeySaveGivesAFile(String filename, String key) {
        assertEquals(key, KeyUtil.normalise(filename));
    }

    @ParameterizedTest(name = "\"{0}\" -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            '  vimrc  '         | vimrc
            'vim rc'            | vim_rc
            'Vim   RC'          | vim_rc
            'vim\trc'           | vim_rc
            'tmux . conf'       | tmux_conf
            '. bashrc'          | bashrc
            'vimrc.'            | vimrc
            'nvim..init'        | nvim_init
            'website-gitignore' | website-gitignore
            'vim_rc'            | vim_rc
            """)
    void normalise_shouldGiveTypedKeysTheirSavedForm(String typed, String key) {
        assertEquals(key, KeyUtil.normalise(typed));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @CsvSource(delimiter = '|', textBlock = """
            ''
            '   '
            '...'
            '. . .'
            """)
    void normalise_shouldBeBlank_whenNothingIsLeft(String typed) {
        assertEquals("", KeyUtil.normalise(typed == null ? "" : typed));
    }

    @Test
    void normalise_shouldGiveTheSameKey_onAMachineSetToTurkish() {
        Locale original = Locale.getDefault();

        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));

            assertEquals("ignore", KeyUtil.normalise("IGNORE"));
            assertEquals("vimrc", KeyUtil.normalise("VIMRC"));

        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void normalise_shouldGiveTheSameForm_whenAppliedTwice() {
        for (String typed : new String[]{"Vim RC", ".tmux.conf", " .Env.Local. ", "IGNORE"}) {
            String once = KeyUtil.normalise(typed);

            assertEquals(once, KeyUtil.normalise(once), typed);
        }
    }
}
