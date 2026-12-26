package com.ironsgrotto.character;

import com.ironsgrotto.IronsGrottoConfig;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.client.config.ConfigManager;

/**
 * Whether the member lets their character be sent, and asking them the first
 * time they press the button.
 *
 * Plugin Hub rule: data an installed plugin didn't send before is opt-in. The
 * answer is the "Send my character" setting (off by default). This shows the
 * same warning, the same way, as ticking that setting does, so nobody has to go
 * looking for it.
 */
@Singleton
class CharacterConsent
{
	private final Client client;
	private final ConfigManager configManager;
	private final IronsGrottoConfig config;

	private volatile boolean asking;

	@Inject
	CharacterConsent(Client client, ConfigManager configManager, IronsGrottoConfig config)
	{
		this.client = client;
		this.configManager = configManager;
		this.config = config;
	}

	boolean isGiven()
	{
		return config.sendCharacter();
	}

	/** Asks, and on Yes turns the setting on and runs {@code onYes} (on the Swing thread). */
	void ask(Runnable onYes)
	{
		if (asking)
		{
			return;
		}
		asking = true;
		SwingUtilities.invokeLater(() ->
		{
			boolean yes;
			try
			{
				yes = confirm();
			}
			finally
			{
				asking = false;
			}

			if (yes)
			{
				configManager.setConfiguration(IronsGrottoConfig.GROUP, IronsGrottoConfig.SEND_CHARACTER_KEY, true);
				onYes.run();
			}
		});
	}

	private boolean confirm()
	{
		String message = "Send your character and worn equipment to your clan profile?\n\n"
			+ IronsGrottoConfig.SEND_CHARACTER_WARNING;
		int result = JOptionPane.showOptionDialog(client.getCanvas(), message, "Are you sure?",
			JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, new String[]{"Yes", "No"}, "No");
		return result == JOptionPane.YES_OPTION;
	}
}
